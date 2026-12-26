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
        assertNull(exact.freshObservation(SignalKey.GEAR, base + 1000))
        assertEquals(0.0, exact.rawGear)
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
    @Test
    fun gearUnknownVetoAndMotionGapFenceRejectReplay() {
        val base = 1_700_000_000_000L
        val d = "1700000000.000 D/tag: eventId: 1110 value: 3"
        val speed = "1700000000.000 D/tag: eventId: 10104 value: 42"
        val live = LeapSignals.merge(LeapState(), listOf(d, speed), base).first
        assertEquals("D", live.freshObservation(SignalKey.GEAR, base)?.value)
        assertNull(live.freshObservation(SignalKey.GEAR, base + 15_001))
        for (raw in listOf("0", "4", "-0.2", "3.9", "NaN", "1e309")) {
            val unknown = LeapSignals.merge(live, listOf("1700000001.000 D/tag: eventId: 1110 value: " + raw), base + 1000).first
            assertNull(unknown.gear)
            assertNull(unknown.freshObservation(SignalKey.GEAR, base + 1000))
            val replay = LeapSignals.merge(unknown, listOf(d), base + 2000).first
            assertNull(replay.freshObservation(SignalKey.GEAR, base + 2000))
        }
        val xml = LeapSignals.merge(live, listOf("1700000001.000 D/tag: <gear type=\"int\">0</gear>"), base + 1000).first
        assertNull(xml.gear)
        val e = SignalFusionEngine()
        e.offer(SignalKey.GEAR, "D", SignalOrigin.LOCAL_LOG, base)
        e.offer(SignalKey.SPEED_KMH, 42f, SignalOrigin.LOCAL_LOG, base)
        e.vetoLocalMotion(SignalKey.GEAR, base + 1000)
        e.vetoLocalMotion(SignalKey.SPEED_KMH, base + 1000)
        assertFalse(e.offer(SignalKey.GEAR, "D", SignalOrigin.LOCAL_LOG, base))
        assertFalse(e.offer(SignalKey.SPEED_KMH, 42f, SignalOrigin.LOCAL_LOG, base))
        assertNull(e.resolve(SignalKey.GEAR, base + 1000))
        assertNull(e.resolve(SignalKey.SPEED_KMH, base + 1000))
        val stale = LeapSignals.merge(live.invalidateMotion(base + 1000), listOf(d, speed), base + 2000).first
        assertNull(stale.freshObservation(SignalKey.GEAR, base + 2000))
        assertNull(stale.freshObservation(SignalKey.SPEED_KMH, base + 2000))
        val recovered = LeapSignals.merge(stale,
            listOf("1700000002.000 D/tag: eventId: 1110 value: 2"), base + 2000).first
        assertEquals("N", recovered.freshObservation(SignalKey.GEAR, base + 2000)?.value)
    }

    @Test
    fun physicalReadOnlyFieldsKeepIndependentTimeAndPowerPairs() {
        val base = 1_700_000_000_000L
        val state = LeapSignals.merge(LeapState(), listOf(
            "1700000000.000 D/tag: eventId: 28110 value: 4",
            "1700000000.000 D/tag: eventId: 28158 value: 25",
            "1700000000.000 D/tag: eventId: 10103 value: 33050",
            "1700000000.000 D/tag: eventId: 3130 value: 350",
            "1700000001.000 D/tag: eventId: 3131 value: -20",
            "1700000001.000 D/tag: TPMSBean{pos=2 singleTirePress=214 singleTireTemp=8}",
        ), base + 1000).first
        assertEquals(25f, state.freshNumber(SignalKey.INSIDE_TEMP_C, base + 1000))
        assertEquals(33050, state.freshNumber(SignalKey.ODOMETER_KM, base + 1000))
        assertEquals(-7f, state.freshPowerKw(base + 1000)!!, 0.01f)
        val pressures = state.freshTirePressures(base + 1000)!!
        assertTrue(pressures[0].isNaN() && pressures[1].isNaN() && pressures[3].isNaN())
        assertEquals(214f, pressures[2])
        val later = LeapSignals.merge(state, listOf(
            "1700000008.000 D/tag: eventId: 3131 value: 30",
            "1700000008.000 D/tag: eventId: 28158 value: 26",
            "1700000008.000 D/tag: mCurElectricity = 100",
            "1700000008.000 D/tag: eventId: 33110 value: 55",
        ), base + 8000).first
        assertNull(later.freshPowerKw(base + 8000))
        assertEquals(base, later.observations[SignalKey.OUTSIDE_TEMP_C]?.timestampMs)
        assertEquals(26f, later.freshNumber(SignalKey.INSIDE_TEMP_C, base + 8000))
        assertNull(later.freshTirePressures(base + 61_001))
        assertNull(later.freshNumber(SignalKey.OUTSIDE_TEMP_C, base + 60_001))
    }

    @Test
    fun rawCarouselNeverEntersPhysicalWheelsOrPairsAfterGap() {
        val base = 1_700_000_000_000L
        val lines = listOf(
            "1700000000.000 D/tag: eventId: 22100 value: 0",
            "1700000000.020 D/tag: eventId: 22107 value: 220",
            "1700000000.080 D/tag: eventId: 22100 value: 3",
            "1700000000.100 D/tag: eventId: 22109 value: 7",
            "1700000000.170 D/tag: eventId: 22107 value: 225",
            "1700000000.180 D/tag: eventId: 22100 value: 9",
            "1700000000.190 D/tag: eventId: 22107 value: 214",
        )
        val s = LeapSignals.merge(LeapState(), lines, base + 200).first
        assertEquals(220f, s.rawTpms.pressures[0]?.value)
        assertEquals(7f, s.rawTpms.temperatures[3]?.value)
        assertNull(s.rawTpms.pressures[3])
        assertNull(s.freshTirePressures(base + 200))
        assertTrue(s.rawTpms.describe(base + 60_101).contains("pos0 -- / --"))
        assertTrue(s.invalidateMotion(base + 200).rawTpms.pressures.isEmpty())
        val mixed = LeapSignals.merge(LeapState(), lines, base + 200, pairRawTpms = false).first
        assertTrue(mixed.rawTpms.pressures.isEmpty())
        assertEquals(s.rawTpms, LeapSignals.merge(s, lines, base + 300).first.rawTpms)
    }

    @Test
    fun invalidSpeedVetoSurvivesRecoveryAndRejectsOldZero() {
        val base = 1_700_000_000_000L
        val zero = "1700000000.000 D/tag: eventId: 10104 value: 0"
        val initial = LeapSignals.merge(LeapState(), listOf(zero), base).first
        assertEquals(0f, initial.freshObservation(SignalKey.SPEED_KMH, base)?.value)
        for (invalid in listOf("eventId: 10104 value: -1", "eventId: 10104 value: 260.1",
            "eventId: 11166 value: -1", "eventId: 11166 value: 261", "eventId: 10104 value: 1e309",
            "node_name:speed--------setTextContent:-0.1", "node_name:speed--------setTextContent:260.1",
            "<speed type=\"float\">NaN</speed>")) {
            val bad = "1700000001.000 D/tag: " + invalid
            val veto = LeapSignals.merge(initial, listOf(bad), base + 1000).first
            assertEquals(base + 1000, veto.speedVetoAt)
            assertNull(veto.freshObservation(SignalKey.SPEED_KMH, base + 1000))
            assertNull(veto.speedKmh)
            val replay = LeapSignals.merge(veto, listOf(zero), base + 2000).first
            assertNull(replay.freshObservation(SignalKey.SPEED_KMH, base + 2000))
            val fresh = LeapSignals.merge(initial, listOf(bad, "1700000002.000 D/tag: eventId: 10104 value: 0"), base + 2000).first
            assertEquals(base + 1000, fresh.speedVetoAt)
            assertEquals(0f, fresh.freshObservation(SignalKey.SPEED_KMH, base + 2000)?.value)
        }
        val unrelated = LeapSignals.merge(initial, listOf("1700000001.000 D/tag: eventId: 3160 value: 60"), base + 1000).first
        assertEquals(0L, unrelated.speedVetoAt)
        assertEquals(0f, unrelated.freshObservation(SignalKey.SPEED_KMH, base + 1000)?.value)
        assertNull(unrelated.freshObservation(SignalKey.SPEED_KMH, base + 15_001))
        val conflict = LeapSignals.merge(initial, listOf("1700000000.000 D/tag: eventId: 10104 value: 1"), base).first
        assertEquals(base, conflict.speedVetoAt)
        assertNull(conflict.freshObservation(SignalKey.SPEED_KMH, base))
        val e = SignalFusionEngine()
        assertTrue(e.offer(SignalKey.SPEED_KMH, 0f, SignalOrigin.LOCAL_LOG, base))
        e.vetoLocalMotion(SignalKey.SPEED_KMH, base + 1000)
        assertNull(e.resolve(SignalKey.SPEED_KMH, base + 1000))
        assertFalse(e.offer(SignalKey.SPEED_KMH, 0f, SignalOrigin.LOCAL_LOG, base))
        assertTrue(e.offer(SignalKey.SPEED_KMH, 20f, SignalOrigin.LOCAL_LOG, base + 2000))
    }

}
