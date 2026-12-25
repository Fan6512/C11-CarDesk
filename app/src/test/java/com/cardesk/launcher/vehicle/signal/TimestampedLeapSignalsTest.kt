package com.cardesk.launcher.vehicle.signal

import com.cardesk.launcher.vehicle.leap.LeapSignals
import com.cardesk.launcher.vehicle.leap.LeapState
import org.junit.Assert.*
import org.junit.Test

class TimestampedLeapSignalsTest {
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
}
