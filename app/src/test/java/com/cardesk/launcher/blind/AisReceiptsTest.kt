package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class AisReceiptsTest {
    @Test fun lateServiceStartCannotResetUserDeadline() {
        assertEquals(1L, AisWire.remaining(15_000L, 14_999L))
        assertEquals(15_000L, AisWire.remaining(15_000L, 0L))
        assertNull(AisWire.remaining(15_000L, 15_000L))
        assertNull(AisWire.remaining(15_001L, 0L))
        assertNull(AisWire.remaining(Long.MIN_VALUE, 10L))
        assertNull(AisWire.remaining(Long.MAX_VALUE, -1L))
    }

    @Test fun failedCleanupQuarantinesWorkerAcrossServiceRecreation() {
        val slot = AisWorkerSlot<Any>()
        val old = Any()
        val next = Any()
        assertTrue(slot.reserve(old))
        assertFalse(slot.reserve(next))
        assertTrue(slot.finish(old, clean = true))
        assertTrue(slot.reserve(next))
        assertFalse(slot.finish(old, clean = true)) // old callback cannot release next
        assertTrue(slot.finish(next, clean = false))
        assertFalse(slot.finish(next, clean = true)) // no later success can erase uncertainty
        assertSame(next, slot.current)
        assertFalse(slot.reserve(Any()))
    }

    @Test fun cleanFinishNeedsSuccessfulReleaseFirst() {
        val r = AisReceipts()
        assertFalse(r.confirmed)
        r.release(0)
        assertFalse(r.confirmed)
        r.finish(1)
        assertTrue(r.confirmed)
    }

    @Test fun deathTimeoutOrPartialReceiptNeverConfirm() {
        for (code in listOf(null, -1, 0, 1)) for (clean in listOf(null, 0, 1, 2)) {
            val r = AisReceipts()
            if (code != null) r.release(code)
            if (clean != null) r.finish(clean)
            assertEquals(code == 0 && clean == 1, r.confirmed)
        }
    }

    @Test fun duplicateAndLateReceiptsAreRejected() {
        val r = AisReceipts()
        r.release(-1)
        assertThrows(IllegalStateException::class.java) { r.release(0) }
        r.finish(1)
        assertThrows(IllegalStateException::class.java) { r.finish(1) }
        assertThrows(IllegalStateException::class.java) { r.release(0) }
        assertFalse(r.confirmed)
    }
}
