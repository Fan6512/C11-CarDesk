package com.cardesk.launcher.vehicle.signal

import com.cardesk.launcher.vehicle.leap.LeapSignals
import com.cardesk.launcher.vehicle.leap.LeapState
import org.junit.Assert.*
import org.junit.Test

class TimestampedLeapSignalsTest {
    @Test fun threadTimeRequiresRecentUnambiguousLocalTime() {
        val utc = java.time.ZoneOffset.UTC
        val now = java.time.Instant.parse("2025-01-01T00:00:01Z").toEpochMilli()
        assertEquals(now - 1500L, LeapSignals.observedAt("12-31 23:59:59.500 1 2 D tag", now, utc))
        assertNull(LeapSignals.observedAt("01-01 00:00:02.000 D tag", now, utc))
        assertNull(LeapSignals.observedAt("12-31 23:00:00.000 D tag", now, utc))
        assertNull(LeapSignals.observedAt("[archive] 12-31 23:59:59.500 D tag", now, utc))
        assertFalse(LeapSignals.hasFreshSignal("D/tag: eventId: 3160 value: 70", now))
        assertFalse(LeapSignals.hasFreshSignal("1735689600.000 D/tag: no signal", now))
        assertTrue(LeapSignals.hasFreshSignal("1735689600.000 D/tag: eventId: 3160 value: 70", now))
    }

    @Test fun logoutInvalidatesCloudBeforeNextPollAndPreservesLocal() {
        var active = true
        val old = java.util.function.BooleanSupplier { active }
        val e = SignalFusionEngine()
        assertTrue(e.bindCloud(old))
        e.offer(SignalKey.SOC_PERCENT, 81, SignalOrigin.CLOUD, 1000)
        e.offer(SignalKey.GEAR, "P", SignalOrigin.LOCAL_LOG, 1000)
        active = false
        assertNull(e.resolve(SignalKey.SOC_PERCENT, 1001))
        assertEquals("P", e.resolve(SignalKey.GEAR, 1001)?.value)
        assertTrue(e.bindCloud { true })
        assertFalse(e.bindCloud(old))
        assertNull(e.resolve(SignalKey.SOC_PERCENT, 1002))
        assertNull(e.resolve(SignalKey.GEAR, 17000))
        assertEquals("P", e.lastLocalDisplay(SignalKey.GEAR, 17000))
        assertNull(e.lastLocalDisplay(SignalKey.GEAR, 302000))
    }

    @Test
    fun `timestamped observations do not restamp siblings or replayed logs`() {
        val base = 1_700_000_000_000L
        val first = LeapSignals.merge(LeapState(), listOf("1700000000.000 D/tag: eventId: 3160 value: 70"), base).first
        val next = LeapSignals.merge(first, listOf(
            "1700000020.000 D/tag: eventId: 10104 value: 12",
            "1700000000.000 D/tag: eventId: 3160 value: 70",
            "1699999999.000 D/tag: eventId: 3160 value: 10",
            "eventId: 3161 value: 50",
        ), base + 20_000L).first
        assertEquals(base, next.observations[SignalKey.SOC_PERCENT]?.timestampMs)
        assertEquals(70, next.observations[SignalKey.SOC_PERCENT]?.value)
        assertEquals(base + 20_000L, next.observations[SignalKey.SPEED_KMH]?.timestampMs)
        assertNull(next.observations[SignalKey.FUEL_PERCENT])
        val engine = SignalFusionEngine()
        for ((key, value) in next.observations) engine.offer(key, value.value, value.source, value.timestampMs)
        assertNull(engine.resolveInt(SignalKey.SOC_PERCENT, base + 20_000L))
        assertEquals(12f, engine.resolveFloat(SignalKey.SPEED_KMH, base + 20_000L)?.value)
        val equal = LeapSignals.merge(next, listOf("1700000021.000 D/tag: eventId: 3160 value: 70"), base + 21_000L).first
        assertEquals(base + 21_000L, equal.observations[SignalKey.SOC_PERCENT]?.timestampMs)
    }

    @Test
    fun `cached raw SOC is not fresh and explicit offset timestamps are accepted`() {
        val base = 1_700_000_000_000L
        val raw = LeapSignals.merge(LeapState(), listOf("eventId: 3160 value: 70"), base).first
        assertEquals(70, raw.socPercent)
        assertNull(raw.freshObservation(SignalKey.SOC_PERCENT, base))
        val dated = LeapSignals.merge(raw, listOf("2023-11-14T22:13:20.000Z D/tag: eventId: 3160 value: 71"), base).first
        assertEquals(71, dated.freshObservation(SignalKey.SOC_PERCENT, base)?.value)
        assertNull(dated.freshObservation(SignalKey.SOC_PERCENT, base + SignalKey.SOC_PERCENT.staleMs + 1))
    }
    @Test
    fun `UDS SOC cadence uses its own bounded TTL without extending other signals`() {
        val base = 1_700_000_000_000L
        val state = LeapState(socUds = 61, udsObservedAt = base)
        assertNull(LeapState(socUds = 61).freshUdsSoc(base))
        assertNull(state.copy(socUds = 101).freshUdsSoc(base))
        assertNull(state.freshUdsSoc(base - 1))
        assertEquals(61, state.freshUdsSoc(base + 60_000L))
        assertEquals(61, state.freshUdsSoc(base + 90_000L))
        assertNull(state.freshUdsSoc(base + 90_001L))

        val future = SignalFusionEngine()
        future.offer(SignalKey.SOC_PERCENT, 61, SignalOrigin.UDS_BMS, base + 100)
        assertNull(future.resolve(SignalKey.SOC_PERCENT, base))
        val e = SignalFusionEngine()
        e.offer(SignalKey.SOC_PERCENT, state.socUds, SignalOrigin.UDS_BMS, state.udsObservedAt)
        e.offer(SignalKey.SOC_PERCENT, 72, SignalOrigin.LOCAL_LOG, base)
        assertEquals(72, e.resolveInt(SignalKey.SOC_PERCENT, base)?.value)
        e.offer(SignalKey.SOC_PERCENT, 90, SignalOrigin.CLOUD, base + 59_000L)
        val fresh = e.resolveInt(SignalKey.SOC_PERCENT, base + 60_000L)!!
        assertEquals(61, fresh.value)
        assertEquals(SignalOrigin.UDS_BMS, fresh.source)
        assertEquals(base, fresh.timestampMs)
        val udsOnly = SignalFusionEngine()
        udsOnly.offer(SignalKey.SOC_PERCENT, state.socUds, SignalOrigin.UDS_BMS, state.udsObservedAt)
        assertNull(udsOnly.lastLocalDisplay(SignalKey.SOC_PERCENT, base + 60_000L))
        // Re-offering the same observation does not refresh its time.
        e.offer(SignalKey.SOC_PERCENT, state.socUds, SignalOrigin.UDS_BMS, state.udsObservedAt)
        assertEquals(90, e.resolveInt(SignalKey.SOC_PERCENT, base + 90_001L)?.value)
        e.clearSource(SignalOrigin.CLOUD)
        assertNull(e.resolve(SignalKey.SOC_PERCENT, base + 90_001L))
        assertEquals(61, udsOnly.lastLocalDisplay(SignalKey.SOC_PERCENT, base + 90_001L))
        assertNull(e.lastLocalDisplay(SignalKey.SOC_PERCENT, base + 300_001L))
    }

    @Test
    fun `invalid scalar and enum inputs cannot overwrite or refresh confirmed observations`() {
        val base = 1_700_000_000_000L
        val initial = LeapSignals.merge(LeapState(), listOf(
            "1700000000.000 D/tag: eventId: 10104 value: 32",
            "1700000000.000 D/tag: eventId: 3160 value: 70",
            "1700000000.000 D/tag: eventId: 301 value: 300",
            "1700000000.000 D/tag: eventId: 1110 value: 3",
            "1700000000.000 D/tag: mChargingState = 1",
        ), base).first
        val invalid = listOf(
            "eventId: 10104 value: -1",
            "eventId: 10104 value: 260.1",
            "eventId: 11166 value: -1",
            "eventId: 11166 value: 261",
            "eventId: 10104 value: 1e309",
            "node_name:speed--------setTextContent:-0.1",
            "node_name:speed--------setTextContent:260.1",
            "<speed type=\"float\">NaN</speed>",
            "<figure type=\"int\">-0.1</figure>",
            "<figure type=\"int\">100.1</figure>",
            "<figure type=\"int\">NaN</figure>",
            "<figure type=\"int\">1e309</figure>",
            "node_name:figure--------setTextContent:101",
            "eventId: 301 value: -0.1",
            "eventId: 301 value: 1500.9",
            "node_name:rangeDynamic--------setTextContent:-0.5",
            "node_name:rangeStandard--------setTextContent:1500.9",
            "CHARGE_REMAIN_DISTANCE ### 1500.9",
            "eventId: 1110 value: -0.2",
            "eventId: 1110 value: 3.9",
            "node_name:gear--------setTextContent:0.9",
            "mChargingState = 2",
            "mChargingState = 1.5",
            "node_name:ChargingInformation--------setTextContent:1",
        )
        assertEquals(5, initial.observations.size)
        invalid.forEach { sample ->
            val line = "1700000001.000 D/tag: $sample"
            val empty = LeapSignals.merge(LeapState(), listOf(line), base + 1000).first
            assertTrue("must not observe: $sample", empty.observations.isEmpty())
            val next = LeapSignals.merge(initial, listOf(line), base + 1000).first
            assertEquals("must not restamp: $sample", initial.observations, next.observations)
            assertEquals(initial.speedKmh, next.speedKmh)
            assertEquals(initial.socPercent, next.socPercent)
            assertEquals(initial.rangeKm, next.rangeKm)
            assertEquals(initial.gear, next.gear)
            assertEquals(initial.charging, next.charging)
        }
        // Numeric upper limits themselves remain valid.
        val exact = LeapSignals.merge(initial, listOf(
            "1700000001.000 D/tag: eventId: 10104 value: 260",
            "1700000001.000 D/tag: eventId: 3160 value: 100",
            "1700000001.000 D/tag: eventId: 301 value: 1500",
            "1700000001.000 D/tag: eventId: 1110 value: 0",
            "1700000001.000 D/tag: mChargingState = 0",
        ), base + 1000).first
        assertEquals(260f, exact.freshObservation(SignalKey.SPEED_KMH, base + 1000)?.value)
        assertEquals(100, exact.freshObservation(SignalKey.SOC_PERCENT, base + 1000)?.value)
        assertEquals(1500, exact.freshObservation(SignalKey.RANGE_EV_KM, base + 1000)?.value)
        assertEquals("P", exact.freshObservation(SignalKey.GEAR, base + 1000)?.value)
        assertEquals(false, exact.freshObservation(SignalKey.CHARGING, base + 1000)?.value)
        assertFalse(SignalFusionEngine.isValid(SignalKey.RANGE_EV_KM, 1500.9))
        assertFalse(SignalFusionEngine.isValid(SignalKey.SOC_PERCENT, Double.NaN))
    }

    @Test
    fun `historical and mixed log batches cannot feed camera edges`() {
        val cold = com.cardesk.launcher.vehicle.leap.LogFileChannel.ReadBatch("old lamps", false)
        val live = com.cardesk.launcher.vehicle.leap.LogFileChannel.ReadBatch("new lamps", true)
        val idle = com.cardesk.launcher.vehicle.leap.LogFileChannel.ReadBatch("", true)
        val dump = com.cardesk.launcher.vehicle.leap.LeapIo.LogDump.Companion
        val none = com.cardesk.launcher.vehicle.leap.LeapIo.Path.NONE
        assertEquals(none, dump.file(cold).actionPath)
        assertEquals(com.cardesk.launcher.vehicle.leap.LeapIo.Path.FILE, dump.file(live).actionPath)
        assertEquals(none, dump.fileAndAdb(cold, "adb lamps").actionPath)
        assertEquals(none, dump.fileAndAdb(live, "adb lamps").actionPath)
        assertEquals(com.cardesk.launcher.vehicle.leap.LeapIo.Path.ADB, dump.fileAndAdb(idle, "adb lamps").actionPath)
        assertEquals("old lamps\nadb lamps", dump.fileAndAdb(cold, "adb lamps").text)
        val now = 1_700_000_010_000L
        val recent = "1700000009.000 D/tag: eventId: 9106 value: 1"
        val lines = listOf(
            "1700000000.000 D/tag: eventId: 9106 value: 1",
            "1700000010.500 D/tag: eventId: 9106 value: 0",
            "1700000008.000 D/tag: eventId: 9106 value: 2",
            "1700000008.500 D/tag: eventId: 9107 value: 1e3",
            "D/tag: eventId: 9107 value: 1",
            "[archive] 1700000009.100 D/tag: eventId: 9106 value: 0",
            recent,
        )
        assertEquals(listOf(now - 1000 to recent), LeapSignals.freshTurnLines(lines, now, 0))
        assertTrue(LeapSignals.freshTurnLines(lines, now + 10, now - 1000).isEmpty())
    }

    @Test
    fun `average oil display expires if no new observation`() {
        val base = 1_700_000_000_000L
        val state = LeapSignals.merge(LeapState(), listOf(
            "1700000000.000 D/tag: updateEnergyData: RE_ELEC_MILE:12 RE_AVERAGE_OIL_CONSUME:7.2 EV_AVERAGE_CONSUME:13.0",
        ), base).first
        val observation = checkNotNull(state.observations[SignalKey.AVG_OIL_L100])
        val engine = SignalFusionEngine()
        engine.offer(SignalKey.AVG_OIL_L100, observation.value, observation.source, observation.timestampMs)
        assertEquals(7.2f, engine.resolveFloat(SignalKey.AVG_OIL_L100, base)?.value)
        assertNull(engine.resolveFloat(SignalKey.AVG_OIL_L100, base + SignalKey.AVG_OIL_L100.staleMs + 1))
    }

    @Test
    fun `SOE never creates or refreshes SOC observation or BEV evidence`() {
        val base = 1_700_000_000_000L
        val soe = "1700000001.000 D/tag: eventId: 3162 value: 71"
        val only = LeapSignals.merge(LeapState(), listOf(soe), base + 1000).first
        assertNull(only.socPercent)
        assertNull(only.freshObservation(SignalKey.SOC_PERCENT, base + 1000))
        val evidence = com.cardesk.launcher.vehicle.powertrain.PowertrainEvidence.of(
            socPercent = (only.freshObservation(SignalKey.SOC_PERCENT, base + 1000)?.value as? Number)?.toInt(),
            rangeEvKm = (only.freshObservation(SignalKey.RANGE_EV_KM, base + 1000)?.value as? Number)?.toInt())
        assertFalse(evidence.socValid)
        assertEquals(com.cardesk.launcher.vehicle.powertrain.PowertrainType.UNKNOWN,
            com.cardesk.launcher.vehicle.powertrain.PowertrainDetector.decideLocal(evidence, base + 1000).type)

        val real = LeapSignals.merge(LeapState(), listOf(
            "1700000000.000 D/tag: eventId: 3160 value: 65"), base).first
        val later = LeapSignals.merge(real, listOf(soe), base + 1000).first
        assertEquals(real.observations, later.observations)
        assertEquals(65, later.socPercent)
        assertNull(later.freshObservation(SignalKey.SOC_PERCENT, base + SignalKey.SOC_PERCENT.staleMs + 1))
    }
}
