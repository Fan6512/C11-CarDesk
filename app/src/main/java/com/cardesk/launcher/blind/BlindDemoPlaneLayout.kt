package com.cardesk.launcher.blind

/** Validated positive planar or interleaved YUV plane layout. Only addresses of actual pixels,
 * not padding, may be used. Last-row padding need not be present in Android's buffer. */
internal class BlindDemoPlaneLayout private constructor(private val width: Int, private val height: Int,
    private val rowStride: Int, private val pixelStride: Int, private val position: Int, private val limit: Int) {
    fun address(x: Int, y: Int): Int? {
        if (x !in 0 until width || y !in 0 until height) return null
        val row = position.toLong()+y.toLong()*rowStride
        val at = row+x.toLong()*pixelStride
        if (row < position || at < row || at >= row+rowStride || at >= limit) return null
        return at.toInt()
    }
    companion object {
        fun verified(width: Int, height: Int, rowStride: Int, pixelStride: Int,
            position: Int, limit: Int): BlindDemoPlaneLayout? {
            if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0 || position < 0 || limit <= position) return null
            val span = (width-1L)*pixelStride+1L
            if (span > rowStride) return null
            val last = position.toLong()+(height-1L)*rowStride+span-1L
            if (last >= limit) return null
            return BlindDemoPlaneLayout(width,height,rowStride,pixelStride,position,limit)
        }
        fun halfCeiling(value: Int): Int = value/2+value%2
    }
}
