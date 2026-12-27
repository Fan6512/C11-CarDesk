package com.cardesk.launcher.blind

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class AisSlotReceiverTest {
    private val shared = ByteBuffer.allocate(AisFrames.BYTES)
    private val receiver = AisSlotReceiver(shared.asReadOnlyBuffer())
    private val both = 0x1aL

    @Test fun mapsSlotsAndCopiesBeforeAcknowledging() {
        for (slot in 0..1) {
            val offset = slot * AisFrames.SLOT
            shared.putInt(offset, 0x801080eb.toInt())
            val events = mutableListOf<String>()
            receiver.receive(slot, 1L, both, { both }, { s, n ->
                events.add("ack:$s:$n")
                shared.putInt(offset, 0)
                true
            }) { camera, pixels ->
                events.add("show:$camera")
                assertEquals(-1, pixels[1])
            }
            assertEquals(listOf("ack:$slot:1", "show:" + if (slot == 0) 3 else 1), events)
        }
    }

    @Test fun staleGenerationHiddenSideAndStopDuringAckNeverDisplay() {
        var current: Long? = both
        val acks = mutableListOf<Long>()
        val ack = { _: Int, n: Long -> acks.add(n); true }
        receiver.receive(0, 1, 0x0a, { current }, ack) { _, _ -> fail() }
        current = 0x12
        receiver.receive(0, 3, 0x12, { current }, ack) { _, _ -> fail() }
        current = both
        receiver.receive(0, 7, both, { current }, { slot, seq ->
            current = null
            ack(slot, seq)
        }) { _, _ -> fail() }
        assertEquals(listOf(1L, 3L, 7L), acks)
    }

    @Test fun replayAndAckFailureTerminateConnection() {
        fun send(rx: AisSlotReceiver, n: Long, ok: Boolean) =
            rx.receive(1, n, both, { null }, { _, _ -> ok }) { _, _ -> fail() }
        send(receiver, 3, true)
        assertThrows(IllegalArgumentException::class.java) { send(receiver, 3, true) }
        assertThrows(IllegalStateException::class.java) { send(receiver, 4, true) }
        val next = AisSlotReceiver(shared.asReadOnlyBuffer())
        assertThrows(IllegalStateException::class.java) { send(next, 1, false) }
        assertThrows(IllegalStateException::class.java) { send(next, 2, true) }
    }

    @Test fun rejectsWritableAndTruncatedConsumerMappings() {
        assertThrows(IllegalArgumentException::class.java) { AisSlotReceiver(shared) }
        assertThrows(IllegalArgumentException::class.java) {
            AisSlotReceiver(ByteBuffer.allocate(1).asReadOnlyBuffer())
        }
    }
}
