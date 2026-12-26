package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class BoundedProcessReadTest {
    private fun clock() = System.nanoTime() / 1_000_000L
    private class FakeProcess(private val hangRead: Boolean, private val hangExit: Boolean = false) : Process() {
        private val ended = CountDownLatch(1)
        val destroyed = AtomicBoolean(false)
        private val input = if (hangRead) object : InputStream() {
            override fun read(): Int {
                // Simulate readLine/pipe that never emits and ignores interruption until destroyed.
                while (true) {
                    try { ended.await(); return -1 } catch (_: InterruptedException) { }
                }
            }
        } else ByteArrayInputStream("D/Other( 123): test\n".toByteArray())
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun waitFor(): Int { if (hangExit) ended.await(); return 0 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !hangExit || ended.await(timeout, unit)
        override fun exitValue(): Int = 0
        override fun isAlive(): Boolean = !destroyed.get() && (hangExit || hangRead)
        override fun destroy() { destroyed.set(true); ended.countDown() }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    @Test fun hungReadIsDestroyedAndGateRecoversAfterCooldown() {
        val hung = FakeProcess(true)
        val healthy = FakeProcess(false)
        val children = ArrayDeque(listOf(hung, healthy))
        val runner = BoundedProcessRead { children.removeFirst() }
        val backoff = LogReadBackoff()
        assertTrue(backoff.begin(0L, true))
        val started = clock()
        try {
            assertNull(runner.read(listOf("fake"), IoDeadline(::clock, 300L), 10))
        } finally {
            backoff.finish(100L, LogReadEvidence.UNCONFIRMED)
        }
        assertTrue(clock() - started < 3_000L)
        assertTrue(hung.destroyed.get())
        assertFalse(backoff.begin(101L, true))
        assertTrue(backoff.begin(60_100L, true))
        val out = runner.read(listOf("fake"), IoDeadline(::clock, 1_000L), 10)
        assertTrue(out?.complete == true)
        backoff.finish(60_101L, LogReadEvidence.READABLE)
        assertEquals(LogReadEvidence.READABLE, backoff.evidence())
    }

    @Test fun eofDoesNotPermitAnUnboundedWaitForChildExit() {
        val child = FakeProcess(false, true)
        val runner = BoundedProcessRead { child }
        val started = clock()
        val result = runner.read(listOf("fake"), IoDeadline(::clock, 300L), 10)
        assertTrue(result == null || !result.complete)
        assertTrue(child.destroyed.get())
        assertTrue(clock() - started < 3_000L)
    }

    @Test fun absoluteBudgetAbortsBlockingOpenOrRead() {
        val waiting = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val start = clock()
        val result = withinIoDeadline(IoDeadline(::clock, 5_000L, start + 300L), {
            cancelled.set(true)
            waiting.countDown()
        }) {
            waiting.await()
            "late-response"
        }
        assertNull(result)
        assertTrue(cancelled.get())
        assertTrue(clock() - start < 3_000L)
    }
}
