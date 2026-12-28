package com.cardesk.launcher.vehicle.signal

import org.junit.Assert.*
import org.junit.Test

class PrivilegeLiveSchemaTest {
    private val now = 1_800_000_000_000L

    // Exact unversioned nested shape from C11CarTool 576dabc6 PrivilegeWebServer.
    // Values are synthetic; actual gear is an opaque numeric string.
    private fun fixture(ts: Long = now, speed: Any? = 42.5, gear: Any? = "2",
                        speedAge: Any? = 300L, gearAge: Any? = 800L): Map<String, Any?> = mapOf(
        "success" to true, "source" to "live-snapshot", "ts" to ts, "daemonActive" to true,
        "telemetry" to mapOf("gear" to gear, "speed" to speed, "batterySoeRaw" to 71,
            "socPercent" to 94, "remainingRangeRaw" to 300, "rangeEvKm" to 310),
        "signals" to mapOf("signal.gear" to gear, "signal.turn" to "left"),
        "fieldAgeMs" to mapOf("speedMs" to speedAge, "gearMs" to gearAge, "turnMs" to 100),
    )

    @Test fun telemetryResentAfterSteeringChangeCannotRefreshSpeed() {
        val engine = SignalFusionEngine()
        val speed = SignalKey.SPEED_KMH
        val resentAt = now + 250
        // ActiveLink may resend filtered speed when a different telemetry field changes.
        val frame = mapOf("type" to "telemetry", "topic" to "telemetry.vehicle",
            "seq" to 9L, "ts" to resentAt, "data" to mapOf("speed" to 42.5))
        assertNull(PrivilegeLiveSchema.parse(frame, resentAt))
        val turn = mapOf("type" to "event", "topic" to "signal.turn", "seq" to 10L,
            "ts" to resentAt, "value" to "left")
        assertNull(PrivilegeLiveSchema.parse(turn, resentAt))

        fun verifySnapshot(at: Long) {
            val snapshot = PrivilegeLiveSchema.parse(fixture(ts = at, speedAge = at - now), at)
            assertTrue(engine.replacePrivilegeLive(snapshot, at))
        }
        verifySnapshot(now)
        verifySnapshot(resentAt)
        assertEquals(now, engine.resolveForDisplay(speed, resentAt)?.timestampMs)
        assertNull(engine.resolve(speed, resentAt))
        verifySnapshot(now + speed.staleMs + 1)
        assertNull(engine.resolveForDisplay(speed, now + speed.staleMs + 1))
    }

    @Test fun actualEnvelopeUsesSenderAgeAndOnlyDisplayCandidate() {
        val engine = SignalFusionEngine()
        val response = fixture()
        val sample = PrivilegeLiveSchema.parse(response, now + 100)!!
        assertEquals(setOf(SignalKey.SPEED_KMH), sample.display.keys)
        assertTrue(engine.replacePrivilegeLive(sample, now + 100))
        val v = engine.resolveForDisplay(SignalKey.SPEED_KMH, now + 100)!!
        assertEquals(42.5f, v.value)
        assertEquals(SignalOrigin.PRIVILEGE_LIVE, v.source)
        assertEquals(now - 300, v.timestampMs)
        assertNull(engine.resolve(SignalKey.SPEED_KMH, now + 100))
        assertNull(engine.resolveForDisplay(SignalKey.GEAR, now))
        assertNull(engine.resolveForDisplay(SignalKey.SOC_PERCENT, now))
        assertNull(engine.resolve(SignalKey.RANGE_EV_KM, now))
        assertNull(engine.resolveForDisplay(SignalKey.SPEED_KMH, now + 14_701))
        // Later HTTP polling of the same physical event must not extend its timestamp.
        assertTrue(engine.replacePrivilegeLive(
            PrivilegeLiveSchema.parse(fixture(now + 1000, speedAge = 1300L), now + 1100), now + 1100))
        assertEquals(now - 300, engine.resolveForDisplay(SignalKey.SPEED_KMH, now + 1100)?.timestampMs)
    }

    @Test fun eachAgeIsIndependentAndUncalibratedInputsStayUnknown() {
        val displayed = PrivilegeLiveSchema.parse(fixture(gear = "D", speedAge = 15_001L), now)!!.display
        assertEquals(setOf(SignalKey.GEAR), displayed.keys)
        assertEquals(now - 800, displayed[SignalKey.GEAR]?.timestampMs)
        assertNull(PrivilegeLiveSchema.parse(fixture(gear = "D", gearAge = null), now)!!.display[SignalKey.GEAR])
        for (bad in listOf(null, "UNKNOWN", 0, "42", -1, 0.5, Double.NaN, Double.POSITIVE_INFINITY, 261)) {
            assertNull(PrivilegeLiveSchema.parse(fixture(speed = bad), now)!!.display[SignalKey.SPEED_KMH])
        }
        for (bad in listOf(null, -1, 2.5, "100", 15_001L)) {
            assertNull(PrivilegeLiveSchema.parse(fixture(speedAge = bad), now)!!.display[SignalKey.SPEED_KMH])
        }
        for (raw in listOf(null, "UNKNOWN", "0", "1", "2", "3", 0, 1, "16777215")) {
            assertNull(PrivilegeLiveSchema.parse(fixture(gear = raw), now)!!.display[SignalKey.GEAR])
        }
        val mismatch = fixture(gear = "P") + ("signals" to mapOf("signal.gear" to "D"))
        assertNull(PrivilegeLiveSchema.parse(mismatch, now)!!.display[SignalKey.GEAR])
        assertNull(PrivilegeLiveSchema.parse(fixture(ts = now + 1), now))
        assertNull(PrivilegeLiveSchema.parse(fixture() + ("schemaVersion" to 2), now))
        assertNull(PrivilegeLiveSchema.parse(fixture() + ("success" to false), now))
        assertNull(PrivilegeLiveSchema.parse(fixture() + ("daemonActive" to false), now))
        assertNull(PrivilegeLiveSchema.parse(fixture() - "fieldAgeMs", now))
        assertNull(PrivilegeLiveSchema.parse(mapOf("soc" to 80, "speed" to 60, "gear" to "P"), now))
    }

    @Test fun disconnectUnknownAndReplayDoNotResurrectCandidateOrClearTrustedData() {
        val e = SignalFusionEngine()
        e.offer(SignalKey.SOC_PERCENT, 65, SignalOrigin.LOCAL_LOG, now - 100)
        e.offer(SignalKey.SOC_PERCENT, 52, SignalOrigin.UDS_BMS, now)
        e.offer(SignalKey.SOC_PERCENT, 81, SignalOrigin.CLOUD, now)
        e.offer(SignalKey.SPEED_KMH, 33f, SignalOrigin.LOCAL_LOG, now)
        fun sample(ts: Long, speed: Any?, age: Any? = 0L) =
            e.replacePrivilegeLive(PrivilegeLiveSchema.parse(fixture(ts, speed, speedAge = age), ts), ts)
        assertTrue(sample(now, 42.5))
        assertEquals(33f, e.resolveForDisplay(SignalKey.SPEED_KMH, now)?.value)
        assertEquals(65, e.resolveInt(SignalKey.SOC_PERCENT, now)?.value)
        assertTrue(sample(now + 1000, "UNKNOWN"))
        // A later snapshot containing an event from before UNKNOWN must not revive it.
        assertTrue(sample(now + 2000, 43, 2000L))
        // Trusted local disappears only by its own TTL, candidate already vetoed.
        assertNull(e.resolveForDisplay(SignalKey.SPEED_KMH, now + 15_001))
        assertEquals(52, e.resolveInt(SignalKey.SOC_PERCENT, now + 15_001)?.value)
        assertFalse(e.replacePrivilegeLive(null, now + 16_000)) // disconnect
        assertTrue(sample(now + 17_000, 45, 3000L)) // cached pre-disconnect
        assertNull(e.resolveForDisplay(SignalKey.SPEED_KMH, now + 17_000))
        assertTrue(sample(now + 18_000, 46, 10L)) // genuine new event
        assertEquals(46f, e.resolveForDisplay(SignalKey.SPEED_KMH, now + 18_000)?.value)
        assertFalse(sample(now + 17_000, 45)) // replay
        assertNull(e.resolveForDisplay(SignalKey.SPEED_KMH, now + 18_000))
        assertEquals(81, e.resolveInt(SignalKey.SOC_PERCENT, now + 90_001)?.value)
    }
}
