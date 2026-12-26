package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.*
import org.junit.Test

class AdbConnectionFenceTest {
    private class Fake(var alive: Boolean = true) {
        var closes = 0
        fun close() { closes++; alive = false }
    }
    private fun fence() = AdbConnectionFence<Fake>({ it.alive }, { it.close() })

    @Test fun stopCancelsPendingAndPreventsStalePublication() {
        val f = fence()
        val old = f.begin("connecting")!!
        val stale = Fake()
        assertTrue(f.track(old, stale))
        f.stop()
        assertEquals(1, stale.closes)
        assertNull(f.live())
        assertFalse(f.ready(old, stale, "2000"))
        assertEquals(AdbConnectionPhase.IDLE, f.snapshot().state)

        val next = f.begin("new")!!
        val fresh = Fake()
        assertTrue(f.track(next, fresh))
        assertTrue(f.ready(next, fresh, "2000"))
        f.failed(old, "late failure")
        assertFalse(f.isReady(old))
        assertTrue(f.isReady(next))
        assertSame(fresh, f.live())
        assertEquals("2000", f.snapshot().shellUid)
    }

    @Test fun deadConnectionDropsUidAndDoesNotReconnect() {
        val f = fence()
        val ticket = f.begin("connecting")!!
        val conn = Fake()
        assertTrue(f.track(ticket, conn))
        assertTrue(f.ready(ticket, conn, "2000"))
        conn.alive = false
        assertEquals(AdbConnectionPhase.FAILED, f.snapshot().state)
        assertEquals("", f.snapshot().shellUid)
        assertNull(f.live())
        assertFalse(f.isReady(ticket))
        assertEquals(1, conn.closes)
    }

    @Test fun invalidUidOrFailedHandshakeCannotPublishReady() {
        val f = fence()
        val ticket = f.begin("connecting")!!
        assertNull(f.begin("concurrent"))
        val conn = Fake()
        assertTrue(f.track(ticket, conn))
        assertFalse(f.ready(ticket, conn, "not an id"))
        f.failed(ticket, "not authorized")
        assertEquals(1, conn.closes)
        assertEquals("not authorized", f.snapshot().failure)
        assertEquals("", f.snapshot().shellUid)
    }

    @Test fun oldAuthorizedCallbackCannotConsumeReplacementConnection() {
        val f = fence()
        val first = f.begin("old")!!
        val old = Fake()
        assertTrue(f.track(first, old))
        assertTrue(f.ready(first, old, "2000"))
        val captured = f.lease(first)!!
        assertSame(old, f.consume(captured))
        f.stop()
        val second = f.begin("new")!!
        val fresh = Fake()
        assertTrue(f.track(second, fresh))
        assertTrue(f.ready(second, fresh, "2000"))
        assertNull(f.lease(first))
        assertNull(f.consume(captured))
        assertSame(fresh, f.consume(f.lease(second)!!))
    }
}
