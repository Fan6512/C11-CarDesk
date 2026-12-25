package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class AisReceiptsTest {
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
