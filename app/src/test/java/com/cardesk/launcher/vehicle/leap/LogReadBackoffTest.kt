package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.*
import org.junit.Test

class LogReadBackoffTest {
    @Test fun declaredPermissionCannotEraseActualFailureAndEveryFailureRenewsCooldown() {
        val gate = LogReadBackoff()
        assertTrue(gate.begin(100L, true))
        gate.finish(110L, false)
        assertTrue(gate.lastProbeFailed())
        assertFalse(gate.begin(1_000L, true))
        assertFalse(gate.begin(60_109L, true))
        assertTrue(gate.begin(60_110L, true))
        gate.finish(60_120L, false)
        assertFalse(gate.begin(60_121L, true))
        assertTrue(gate.begin(120_120L, true))
        gate.finish(120_130L, true)
        assertFalse(gate.lastProbeFailed())
        assertTrue(gate.begin(120_131L, true))
    }

    @Test fun actualGrantChangeOrExplicitRecheckAllowsOnlyOneEarlyProbe() {
        val gate = LogReadBackoff()
        assertTrue(gate.begin(0L, false))
        gate.finish(1L, false)
        assertFalse(gate.begin(2L, false))
        assertTrue(gate.begin(3L, true))
        gate.finish(4L, false)
        assertFalse(gate.begin(5L, true))
        gate.requestRetry()
        assertTrue(gate.begin(6L, true))
        assertFalse(gate.begin(6L, true))
        gate.finish(7L, false)
        assertFalse(gate.begin(8L, true))
    }

    @Test fun genuineDenialAndStaleProbeCannotBeReadAsConfirmation() {
        val gate = LogReadBackoff()
        assertEquals(LogReadEvidence.NOT_TESTED, gate.evidence())
        assertTrue(gate.begin(0L, true))
        gate.finish(10L, LogReadEvidence.DENIED)
        assertEquals(LogReadEvidence.DENIED, gate.evidence())
        gate.requestRetry()
        assertEquals(LogReadEvidence.NOT_TESTED, gate.evidence())
        assertTrue(gate.begin(11L, true))
        gate.requestRetry() // In-flight result predates a fresh authorization check.
        gate.finish(12L, LogReadEvidence.READABLE)
        assertEquals(LogReadEvidence.NOT_TESTED, gate.evidence())
        assertTrue(gate.begin(13L, true))
        gate.finish(14L, LogReadEvidence.READABLE)
        assertEquals(LogReadEvidence.READABLE, gate.evidence())
    }
}
