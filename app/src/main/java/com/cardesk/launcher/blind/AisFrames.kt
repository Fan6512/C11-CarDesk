package com.cardesk.launcher.blind

import java.nio.ByteBuffer

/** MOD92 LegacyAisFrame.copyVisible and RawYuvProgram, unprojected parked view.
 * One synchronous owner. A slot is reusable only after the consumer has returned. */
internal class AisFrames(private val write: ByteBuffer?, private val read: ByteBuffer) {
    /** A remote consumer owns only a read-only mapping. */
    constructor(read: ByteBuffer) : this(null, read)

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 960
        const val SOURCE_BYTES = 3840 * 1300
        const val SLOT = WIDTH * HEIGHT * 2
        const val BYTES = SLOT * 2

        // LegacyAisWorker index -> physical camera 0/3 -> LegacyAisFrameIngress.logicalCamera.
        fun logicalCamera(index: Int): Int = when (index) {
            0 -> BlindSourcePlan.CAMERA_RIGHT
            1 -> BlindSourcePlan.CAMERA_LEFT
            else -> throw IllegalArgumentException("AIS slot")
        }

        private fun rgb(y: Int, u: Int, v: Int): Int {
            val l = 76309 * (y - 16)
            val r = ((l + 104597 * v + 32768) shr 16).coerceIn(0, 255)
            val g = ((l - 25675 * u - 53279 * v + 32768) shr 16).coerceIn(0, 255)
            val b = ((l + 132201 * u + 32768) shr 16).coerceIn(0, 255)
            return -0x1000000 or (r shl 16) or (g shl 8) or b
        }
    }

    init {
        require(write == null || (write.capacity() == BYTES && !write.isReadOnly))
        require(read.capacity() == BYTES && read.isReadOnly)
    }

    // JNI buffer is borrowed for this callback only. Never retain its address or padding.
    fun copy(index: Int, source: ByteBuffer) {
        require(index in 0..1 && source.remaining() >= SOURCE_BYTES)
        val src = source.duplicate()
        val dst = checkNotNull(write).duplicate()
        dst.clear()
        dst.position(index * SLOT)
        repeat(HEIGHT) { row ->
            val offset = source.position() + row * 3840
            src.limit(offset + WIDTH * 2)
            src.position(offset)
            dst.put(src)
        }
    }

    fun unpack(index: Int, pixels: IntArray) {
        require(index in 0..1 && pixels.size == WIDTH * HEIGHT)
        val src = read.duplicate()
        src.clear()
        src.position(index * SLOT)
        var i = 0
        while (i < pixels.size) {
            val u = (src.get().toInt() and 255) - 128
            val y0 = src.get().toInt() and 255
            val v = (src.get().toInt() and 255) - 128
            val y1 = src.get().toInt() and 255
            pixels[i++] = rgb(y0, u, v)
            pixels[i++] = rgb(y1, u, v)
        }
    }
}
