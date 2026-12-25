package com.cardesk.launcher.blind

import android.content.res.Resources
import android.graphics.ImageFormat
import android.media.Image
import android.os.SystemClock
import com.cardesk.launcher.R
import java.io.DataInputStream

/** Isolated fixed-asset demonstration, not a live source or display authorization path. */
internal object BlindDemoPlayback {
    data class Settings(val window: BlindPreviewSettings.Window, val corrected: Boolean)
    data class Frame(val pixels: IntArray, val sequence: Int)
    enum class End { Completed, Cancelled, Failed, Busy, CleanupUnconfirmed }
    // No overlap even when a prior dialog detaches while the worker is stopping.
    private val gate = BlindDemoDecoderGate()

    fun play(resources: Resources, cancelled: () -> Boolean, settings: () -> Settings,
        frame: (Frame) -> Unit): End {
        if (cancelled()) return End.Cancelled
        when (gate.tryStart()) {
            BlindDemoDecoderGate.Start.Started -> Unit
            BlindDemoDecoderGate.Start.Busy -> return End.Busy
            BlindDemoDecoderGate.Start.CleanupUnconfirmed -> return End.CleanupUnconfirmed
        }
        var decoder: BlindAndroidAvcDecoder? = null
        var result = End.Failed
        var released = false
        try {
            val bytes = ByteArray(BlindDemoClip.SIZE)
            DataInputStream(resources.openRawResource(R.raw.blind_demo_avc)).use {
                it.readFully(bytes); check(it.read() == -1)
            }
            val clip = BlindDemoClip.parse(bytes)
            if (cancelled()) return End.Cancelled
            val pending = mutableMapOf<Long,Int>()
            var projected: Pair<Long,IntArray>? = null
            var next = 0; var displayed = 0
            val codec = BlindAndroidAvcDecoder { pts, image ->
                check(!cancelled() && pending.containsKey(pts) && projected == null)
                projected = pts to project(image,settings(),cancelled)
            }
            decoder = codec
            codec.start(clip.config)
            val deadline = SystemClock.uptimeMillis()+6000L
            val start = SystemClock.uptimeMillis()
            while (!cancelled() && SystemClock.uptimeMillis() < deadline && displayed < BlindDemoClip.PLAYBACK_FRAMES) {
                if (next < clip.units.size) {
                    val token = (next+1)*BlindDemoClip.FRAME_PERIOD_US
                    if (codec.queue(clip.units[next],token)) { pending[token] = next; next++ }
                }
                val output = codec.take()
                if (output == null) { check(projected == null); Thread.sleep(10L); continue }
                check(!output.invalid && output.decodedBytes > 0)
                val index = requireNotNull(pending.remove(output.ptsUs))
                val content = requireNotNull(projected); projected = null
                check(content.first == output.ptsUs && index == displayed)
                // Only fixed fixture cadence. Never substitute this for a live source PTS/capture time.
                val target = start + index*BlindDemoClip.FRAME_PERIOD_US/1000L
                while (!cancelled() && SystemClock.uptimeMillis() < target) Thread.sleep(10L)
                if (cancelled()) break
                frame(Frame(content.second,index)); displayed++
            }
            result = when {
                cancelled() -> End.Cancelled
                displayed == BlindDemoClip.PLAYBACK_FRAMES -> End.Completed
                else -> End.Failed
            }
        } catch (_: Exception) {
            result = if (cancelled()) End.Cancelled else End.Failed
        } finally {
            released = try { decoder?.close(); true } catch (_: Exception) { false }
            // Unknown native release is not a permit to start another decoder in this process.
            gate.finish(released)
            if (!released) result = End.CleanupUnconfirmed
        }
        return result
    }

    /** Synchronously convert only the decoder-owned image; no Image/Plane/ByteBuffer can escape. */
    private fun project(image: Image, settings: Settings, cancelled: () -> Boolean): IntArray {
        val rect = image.cropRect
        val width = FisheyeProjection.SOURCE_WIDTH; val height = FisheyeProjection.SOURCE_HEIGHT
        check(image.format == ImageFormat.YUV_420_888 && image.planes.size == 3 &&
            BlindAvcOutputGeometry.matches(width,height,image.width,image.height,rect.left,rect.right-1,rect.top,rect.bottom-1))
        val planes = image.planes
        val buffers = planes.map { it.buffer.duplicate() }
        val layouts = planes.mapIndexed { i,p ->
            val planeWidth = if (i == 0) image.width else BlindDemoPlaneLayout.halfCeiling(image.width)
            val planeHeight = if (i == 0) image.height else BlindDemoPlaneLayout.halfCeiling(image.height)
            val buffer = buffers[i]
            requireNotNull(BlindDemoPlaneLayout.verified(planeWidth,planeHeight,p.rowStride,p.pixelStride,
                buffer.position(),buffer.limit()))
        }
        fun channel(plane: Int, x: Int, y: Int): Int {
            val at = requireNotNull(layouts[plane].address(x,y))
            return buffers[plane].get(at).toInt() and 255
        }
        val map = BlindDemoProjection.mapping(settings.window,settings.corrected)
        val out = IntArray(map.size)
        for (y in 0 until BlindDemoProjection.HEIGHT) {
            check(!cancelled())
            for (x in 0 until BlindDemoProjection.WIDTH) {
                val p = map[y*BlindDemoProjection.WIDTH+x]
                out[y*BlindDemoProjection.WIDTH+x] = if (p < 0) 0xff242424.toInt() else {
                    val sx = p%width+rect.left; val sy = p/width+rect.top
                    val l = (channel(0,sx,sy)-16).coerceAtLeast(0)
                    val u = channel(1,sx/2,sy/2)-128; val v = channel(2,sx/2,sy/2)-128
                    val r = ((298*l+409*v+128) shr 8).coerceIn(0,255)
                    val g = ((298*l-100*u-208*v+128) shr 8).coerceIn(0,255)
                    val b = ((298*l+516*u+128) shr 8).coerceIn(0,255)
                    0xff000000.toInt() or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return out
    }
}
