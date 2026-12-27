package com.cardesk.launcher.blind

import java.io.File
import java.nio.ByteBuffer

/** One call on a dedicated worker. Cancellation never races nativeClose against nativeRead. */
internal class AisSession(private val marker: File, private val engine: Engine) {
    interface Engine {
        fun create(): Long
        fun status(handle: Long): Int
        fun read(handle: Long, index: Int, receive: (Int, ByteBuffer) -> Unit): Int
        fun close(handle: Long): Int
    }

    /** Supplied by the OEM arbiter. Local ownership or a foreground window alone is insufficient. */
    interface Lease {
        fun acquire(): Boolean
        fun parkedAndClear(): Boolean
        fun releaseConfirmed(): Boolean
    }

    enum class End { BLOCKED, STOPPED, FAILED, UNCONFIRMED }

    fun run(lease: Lease, frames: AisFrames, active: () -> Boolean,
            display: (Int, IntArray) -> Unit): End {
        if (!active() || !marker.createNewFile()) return End.BLOCKED
        var claimed = false
        var claimKnown = false
        var handle = 0L
        var unsafeRead = false
        var attempted = false
        var end = End.BLOCKED
        val worker = Thread.currentThread()
        try {
            claimed = lease.acquire()
            claimKnown = true
            if (claimed && active() && lease.parkedAndClear()) {
                val pixels = IntArray(AisFrames.WIDTH * AisFrames.HEIGHT)
                attempted = true
                handle = engine.create()
                check(handle != 0L)
                check(engine.status(handle) == 0)
                var index = 0
                while (active() && lease.parkedAndClear()) {
                    var copied = false
                    val expected = index
                    val code = engine.read(handle, expected) { channel, source ->
                        check(Thread.currentThread() === worker && channel == expected && !copied)
                        if (active()) {
                            frames.copy(channel, source)
                            copied = true
                        }
                    }
                    if (code == -10000) unsafeRead = true // READ_SESSION_UNSAFE
                    if (!active()) break
                    check(code == 0 && copied)
                    if (!lease.parkedAndClear()) break
                    frames.unpack(index, pixels)
                    // Sink consumes synchronously. It must not retain the reused pixel array.
                    if (!active() || !lease.parkedAndClear()) break
                    display(index, pixels)
                    index = 1 - index
                }
                end = End.STOPPED
            }
        } catch (_: Exception) {
            end = End.FAILED
        } catch (_: LinkageError) {
            end = End.FAILED
        } finally {
            val closed = !attempted || (handle != 0L && runCatching { engine.close(handle) == 0 }.getOrDefault(false))
            val released = closed && !unsafeRead && claimKnown &&
                (!claimed || runCatching { lease.releaseConfirmed() }.getOrDefault(false))
            if (!released || !marker.delete()) end = End.UNCONFIRMED
        }
        return end
    }
}
