package com.cardesk.launcher.blind

import java.nio.ByteBuffer

/**
 * Receive MOD92 FRAME messages on one serial consumer, one instance per authenticated
 * connection. The caller must stop on failure and unmap only after this consumer exits.
 * Visibility includes the generation and logical camera mask. Sequence gaps are valid
 * when the producer skipped busy slots. Never hold a shared slot across display I/O.
 */
internal class AisSlotReceiver(mapping: ByteBuffer) {
    private val frames = AisFrames(mapping)
    private val last = LongArray(2)
    private val pixels = IntArray(AisFrames.WIDTH * AisFrames.HEIGHT)
    private var available = true

    fun receive(slot: Int, sequence: Long, visibility: Long, current: () -> Long?,
                ack: (Int, Long) -> Boolean, display: (Int, IntArray) -> Unit) {
        check(available)
        available = false
        val camera = AisFrames.logicalCamera(slot)
        require(sequence > last[slot])
        last[slot] = sequence
        val visible = visibility and (1L shl camera) != 0L
        val consume = try {
            (visible && current() == visibility).also { if (it) frames.unpack(slot, pixels) }
        } finally {
            check(ack(slot, sequence)) { "AIS slot ACK failed" }
        }
        // ACK permits overwrite immediately. Only private pixels are accessed from here.
        if (consume && current() == visibility) display(camera, pixels)
        available = true
    }
}
