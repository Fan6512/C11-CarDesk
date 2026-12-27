package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

class AisSessionTest {
    @get:Rule val folder = TemporaryFolder()
    private val slots = ByteBuffer.allocate(AisFrames.BYTES)
    private val frames = AisFrames(slots, slots.asReadOnlyBuffer())
    private val src = ByteBuffer.allocate(AisFrames.SOURCE_BYTES + 7).apply { position(7) }
    private val marker get() = File(folder.root, "ais.pending")
    private var active = true
    private var clear = true
    private var accepted = true
    private var released = true
    private var closeCode = 0
    private var readCode = 0
    private var afterRead: () -> Unit = {}
    private val events = mutableListOf<String>()
    private val lease = object : AisSession.Lease {
        override fun acquire() = accepted.also { events.add("claim") }
        override fun parkedAndClear() = clear
        override fun releaseConfirmed() = released.also { events.add("release") }
    }
    private val engine = object : AisSession.Engine {
        override fun create() = 7L.also { assertTrue(marker.exists()); events.add("open") }
        override fun status(handle: Long) = 0
        override fun read(handle: Long, index: Int, receive: (Int, ByteBuffer) -> Unit): Int {
            events.add("read$index")
            receive(index, src)
            afterRead()
            return readCode
        }
        override fun close(handle: Long) = closeCode.also { events.add("close") }
    }
    private fun runOnce() = AisSession(marker, engine).run(lease, frames, { active }) { index, _ ->
        events.add("show$index")
        if (index == 1) active = false
    }

    @Test fun paddedUYVYUsesSourcePositionAndDistinctSlots() {
        src.putInt(7, 0x801080eb.toInt())
        src.putInt(7 + 3840, 0x5a51f051)
        src.putInt(7 + 959*3840 + 2556, 0x801080eb.toInt())
        frames.copy(1, src)
        assertEquals(7, src.position())
        assertEquals(0, slots.getInt(0))
        val pixels = IntArray(1280*960)
        frames.unpack(1, pixels)
        assertEquals(0xff000000.toInt(), pixels[0])
        assertEquals(-1, pixels[1])
        assertEquals(0xfffe0000.toInt(), pixels[1280])
        assertEquals(-1, pixels.last())
        src.limit(src.limit()-1)
        assertThrows(IllegalArgumentException::class.java) { frames.copy(0, src) }
        assertThrows(IllegalArgumentException::class.java) { frames.copy(2, src.clear() as ByteBuffer) }
    }

    @Test fun bothChannelsThenCloseBeforeRelease() {
        assertEquals(AisSession.End.STOPPED, runOnce())
        assertEquals(listOf("claim","open","read0","show0","read1","show1","close","release"), events)
        assertFalse(marker.exists())
    }
    @Test fun interruptedSessionBlocksFreshInstance() {
        marker.createNewFile()
        assertEquals(AisSession.End.BLOCKED, runOnce())
        assertTrue(events.isEmpty())
    }
    @Test fun deniedLeaseNeverOpens() {
        accepted = false
        assertEquals(AisSession.End.BLOCKED, runOnce())
        assertEquals(listOf("claim"), events)
    }
    @Test fun preemptionDiscardsLateCallback() {
        afterRead = { clear = false }
        assertEquals(AisSession.End.STOPPED, runOnce())
        assertEquals(listOf("claim","open","read0","close","release"), events)
    }
    @Test fun failedCloseRetainsOwnership() {
        closeCode = -1
        afterRead = { clear = false }
        assertEquals(AisSession.End.UNCONFIRMED, runOnce())
        assertEquals("close", events.last())
        assertEquals(AisSession.End.BLOCKED, runOnce())
    }
    @Test fun unsafeNativeReadQuarantinedEvenAfterSuccessfulClose() {
        readCode = -10000
        assertEquals(AisSession.End.UNCONFIRMED, runOnce())
        assertEquals(listOf("claim","open","read0","close"), events)
        assertTrue(marker.exists())
    }
    @Test fun peerReleaseFailureBlocksRestart() {
        released = false
        afterRead = { clear = false }
        assertEquals(AisSession.End.UNCONFIRMED, runOnce())
        assertEquals(AisSession.End.BLOCKED, runOnce())
    }
}
