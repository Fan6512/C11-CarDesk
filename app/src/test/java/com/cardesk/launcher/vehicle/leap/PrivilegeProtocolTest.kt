package com.cardesk.launcher.vehicle.leap

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class PrivilegeProtocolTest {
    @Test fun matchesOnlyReadOnlyKnownProtocolEnvelope() {
        assertTrue(PrivilegeProtocol.infoMatches(true, "C11Privilege", 42, 8092, 8092))
        for (success in listOf(null, false, "true", 1))
            assertFalse(PrivilegeProtocol.infoMatches(success, "C11Privilege", 42, 8092, 8092))
        for (pid in listOf(null, 0, -1, "42", 1.5, Double.NaN))
            assertFalse(PrivilegeProtocol.infoMatches(true, "C11Privilege", pid, 8092, 8092))
        assertFalse(PrivilegeProtocol.infoMatches(true, "other", 42, 8092, 8092))
        assertFalse(PrivilegeProtocol.infoMatches(true, "C11Privilege", 42, "8092", 8092))
        assertFalse(PrivilegeProtocol.infoMatches(true, "C11Privilege", 42, 8080, 8092))
    }

    @Test fun onlyKnownPreDispatchAbsenceAllowsAlternateRoute() {
        assertTrue(PrivilegeProtocol.preflightFailure(PrivilegeProtocol.Failure.OFFLINE).canFallback)
        for (failure in PrivilegeProtocol.Failure.entries) {
            if (failure != PrivilegeProtocol.Failure.OFFLINE)
                assertFalse(PrivilegeProtocol.preflightFailure(failure).canFallback)
            assertFalse(PrivilegeProtocol.dispatched(failure, false).canFallback)
        }
        assertEquals(WriteOutcome.DENIED,
            PrivilegeProtocol.dispatched(PrivilegeProtocol.Failure.DENIED, false))
        assertEquals(WriteOutcome.UNCONFIRMED, PrivilegeProtocol.dispatched(null, false))
        assertEquals(WriteOutcome.ACCEPTED, PrivilegeProtocol.dispatched(null, true))
        assertFalse(WriteOutcome.ACCEPTED.canFallback)
    }

    @Test fun unauthorizedOrRedirectResponseNeverAccepted() {
        assertEquals(PrivilegeProtocol.Failure.DENIED, PrivilegeProtocol.responseFailure(401))
        assertEquals(PrivilegeProtocol.Failure.DENIED, PrivilegeProtocol.responseFailure(403))
        assertEquals(PrivilegeProtocol.Failure.HTTP, PrivilegeProtocol.responseFailure(302))
        assertNull(PrivilegeProtocol.responseFailure(200))
    }

    @Test fun boundedResponseRejectsOverflowAndExpiryWithoutPartialSuccess() {
        assertArrayEquals(byteArrayOf(1, 2, 3),
            PrivilegeProtocol.readBounded(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3) { false })
        assertThrows(PrivilegeProtocol.ResponseTooLarge::class.java) {
            PrivilegeProtocol.readBounded(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3) { false }
        }
        var checks = 0
        assertThrows(PrivilegeProtocol.DeadlineExceeded::class.java) {
            PrivilegeProtocol.readBounded(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3) { ++checks == 2 }
        }
    }
    @Test fun acceptedSeatWriteWithoutMatchingReadbackCannotProbeAnotherKeyOrRoute() {
        var readbacks = 0
        var additionalDispatches = 0
        val result = WriteOutcome.ACCEPTED.requireReadback { readbacks++; false }
            .ifNotDispatched { additionalDispatches++; WriteOutcome.ACCEPTED }
        assertEquals(WriteOutcome.UNCONFIRMED, result)
        assertEquals(1, readbacks)
        assertEquals(0, additionalDispatches)

        assertEquals(WriteOutcome.UNCONFIRMED, WriteOutcome.ACCEPTED.requireReadback { error("readback unavailable") })
        assertEquals(WriteOutcome.ACCEPTED, WriteOutcome.ACCEPTED.requireReadback { true })
    }

    @Test fun unknownOrDeniedBackHomeBroadcastNeverAttemptsAnotherBack() {
        var fallbackCalls = 0
        for (outcome in listOf(WriteOutcome.DENIED, WriteOutcome.UNCONFIRMED, WriteOutcome.ACCEPTED)) {
            assertEquals(outcome, outcome.ifNotDispatched { fallbackCalls++; WriteOutcome.ACCEPTED })
        }
        assertEquals(0, fallbackCalls)
        assertEquals(WriteOutcome.ACCEPTED,
            WriteOutcome.NOT_DISPATCHED.ifNotDispatched { fallbackCalls++; WriteOutcome.ACCEPTED })
        assertEquals(1, fallbackCalls)
    }

    @Test fun onlyUnattemptedSeatCandidateMayAdvanceAndNonAcceptedDoesNotReadBack() {
        var readbacks = 0
        var further = 0
        for (result in listOf(WriteOutcome.DENIED, WriteOutcome.UNCONFIRMED, WriteOutcome.NOT_DISPATCHED)) {
            val observed = result.requireReadback { readbacks++; true }
            assertEquals(result, observed)
            observed.ifNotDispatched { further++; WriteOutcome.NOT_DISPATCHED }
        }
        assertEquals(0, readbacks)
        assertEquals(1, further)
    }

    @Test fun selectedAuthorizedShellWithoutCompleteReceiptNeverFallsBack() {
        var further = 0
        for (receipt in listOf(null, "")) {
            val result = completedShellOutcome(receipt)
                .ifNotDispatched { further++; WriteOutcome.ACCEPTED }
            assertEquals(WriteOutcome.UNCONFIRMED, result)
        }
        assertEquals(WriteOutcome.ACCEPTED, completedShellOutcome("complete transport response"))
        assertEquals(0, further)
    }

}
