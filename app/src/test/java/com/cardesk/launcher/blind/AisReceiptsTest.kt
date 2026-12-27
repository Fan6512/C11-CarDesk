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

    @Test fun unmapFailureNeverConfirmsEvenAfterSuccessfulNativeAndFdClose() {
        val actions = mutableListOf<String>()
        val unmapError = IllegalStateException("unmap")
        val exit = AisLocalCleanup.complete(true,
            unmap = { actions.add("unmap"); throw unmapError },
            nativeClose = { actions.add("native"); 0 },
            memoryClose = { actions.add("memory") })
        assertEquals(listOf("unmap", "native", "memory"), actions)
        assertSame(unmapError, exit.unmapResult.exceptionOrNull())
        assertEquals(0, exit.releaseCode) // preserve actual native result
        assertTrue(exit.memoryResult.isSuccess)
        assertFalse(exit.clean)
        val r = AisReceipts()
        r.release(exit.releaseCode)
        r.finish(if (exit.clean) 1 else 0)
        assertFalse(r.confirmed)
        val slot = AisWorkerSlot<Any>()
        val worker = Any()
        assertTrue(slot.reserve(worker))
        assertTrue(slot.finish(worker, exit.clean))
        assertFalse(slot.reserve(Any()))
    }

    @Test fun preservesMultipleCleanupFailuresAndRequiresEveryLocalCheck() {
        val nativeError = IllegalStateException("native")
        val memoryError = IllegalStateException("memory")
        val exit = AisLocalCleanup.complete(true, {},
            { throw nativeError }, { throw memoryError })
        assertSame(nativeError, exit.nativeResult.exceptionOrNull())
        assertSame(memoryError, exit.memoryResult.exceptionOrNull())
        assertEquals(-1, exit.releaseCode)
        assertFalse(exit.clean)
        assertEquals(7, AisLocalCleanup.complete(true, {}, { 7 }, {}).releaseCode)
        assertFalse(AisLocalCleanup.complete(true, {}, { 7 }, {}).clean)
        assertFalse(AisLocalCleanup.complete(true, {}, { 0 }, { throw memoryError }).clean)
        assertFalse(AisLocalCleanup.complete(false, {}, { 0 }, {}).clean)
        assertTrue(AisLocalCleanup.complete(true, {}, { 0 }, {}).clean)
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
