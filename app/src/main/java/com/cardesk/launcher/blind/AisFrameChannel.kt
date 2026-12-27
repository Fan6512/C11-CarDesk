package com.cardesk.launcher.blind

import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SharedMemory
import java.io.Closeable

/**
 * FRAME/ACK portion of the original Messenger contract. One instance per authenticated
 * same-APK binding, on its serial receiver thread. The caller owns the shared descriptor
 * and the STOP/FINISHED handshake. Closing this mapping says nothing about native release.
 */
internal class AisFrameChannel(
    memory: SharedMemory,
    private val service: Messenger,
    private val reply: Messenger,
) : Closeable {
    private val owner = Thread.currentThread()
    private val mapping = memory.also { require(it.size == AisFrames.BYTES) }.mapReadOnly()
    private val receiver = try {
        AisSlotReceiver(mapping)
    } catch (failure: Throwable) {
        SharedMemory.unmap(mapping)
        throw failure
    }
    private var closed = false
    private var consuming = false

    /** The binding must stop on any exception. A null visibility revokes display immediately. */
    fun frame(message: Message, current: () -> Long?, display: (Int, IntArray) -> Unit) {
        check(Thread.currentThread() === owner && !closed && !consuming)
        consuming = true
        try {
            require(message.sendingUid == Process.myUid() && message.what == AisWire.FRAME)
            val data = message.data
            require(data.containsKey("visibility") && data.containsKey("sequence"))
            receiver.receive(message.arg1, data.getLong("sequence"), data.getLong("visibility"),
                current, ::acknowledge, display)
        } catch (failure: Throwable) {
            consuming = false
            close()
            throw failure
        } finally {
            consuming = false
        }
    }

    private fun acknowledge(slot: Int, sequence: Long): Boolean {
        val ack = Message.obtain(null, AisWire.ACK, slot, 0)
        ack.replyTo = reply
        ack.data = Bundle().apply { putLong("sequence", sequence) }
        service.send(ack)
        return true
    }

    override fun close() {
        check(Thread.currentThread() === owner && !consuming)
        if (!closed) {
            closed = true
            SharedMemory.unmap(mapping)
        }
    }
}
