package com.cardesk.launcher.blind

import kotlin.math.*

/** Synthetic model only. Orientation/scale illustrate the saved controls, not measured C11 calibration. */
internal object BlindDemoProjection {
    const val WIDTH = 240
    const val HEIGHT = 192
    fun pixel(u: Double, v: Double, window: BlindPreviewSettings.Window, corrected: Boolean): Pair<Int,Int>? {
        if (!u.isFinite() || !v.isFinite() || u !in 0.0..1.0 || v !in 0.0..1.0) return null
        return pixelNormalized(u,v,window.normalized(),corrected)
    }
    fun mapping(window: BlindPreviewSettings.Window, corrected: Boolean): IntArray {
        val w = window.normalized()
        return IntArray(WIDTH*HEIGHT) { i ->
            val p = pixelNormalized((i%WIDTH+0.5)/WIDTH,(i/WIDTH+0.5)/HEIGHT,w,corrected)
            if (p == null) -1 else p.second*FisheyeProjection.SOURCE_WIDTH+p.first
        }
    }
    private fun pixelNormalized(u: Double, v: Double, w: BlindPreviewSettings.Window, corrected: Boolean): Pair<Int,Int>? {
        val a = if (w.mirror) FisheyeProjection.mirrorU(u) else u
        val (x,y) = when(w.rotation) {
            90 -> v to 1-a
            180 -> 1-a to 1-v
            270 -> 1-v to a
            else -> a to v
        }
        val zoom = w.zoom/100.0
        val src = if (corrected) {
            // Use the existing radial projection for the neutral view. For the demo ONLY, move the
            // virtual viewport using bounded spherical yaw/pitch; this is not real-side calibration.
            val sx = (2*x-1)*FisheyeProjection.HALF_FOV_TAN/zoom
            val sy = (2*y-1)*FisheyeProjection.HALF_FOV_TAN/zoom/(w.width.toDouble()/w.height)
            val yaw = Math.toRadians(w.yaw.toDouble()); val pitch = Math.toRadians(w.pitch.toDouble())
            val dx = cos(yaw)*sx+sin(yaw)
            val dz = -sin(yaw)*sx+cos(yaw)
            val dy = cos(pitch)*sy+sin(pitch)*dz
            val z = -sin(pitch)*sy+cos(pitch)*dz
            val r = hypot(dx,dy)
            val theta = atan2(r,z)
            if (theta > FisheyeProjection.THETA_LIMIT_RAD) return null
            val radial = FisheyeProjection.radiusPx(theta)
            val factor = if (r > 1e-9) radial/r else 0.0
            FisheyeProjection.CENTER_X+dx*factor to FisheyeProjection.CENTER_Y+dy*factor
        } else {
            ((x-0.5)/zoom+0.5)*FisheyeProjection.SOURCE_WIDTH to
                ((y-0.5)/zoom+0.5)*FisheyeProjection.SOURCE_HEIGHT
        }
        val px = src.first; val py = src.second
        if (!px.isFinite() || !py.isFinite() || px < 0 || py < 0 ||
            px >= FisheyeProjection.SOURCE_WIDTH || py >= FisheyeProjection.SOURCE_HEIGHT) return null
        return px.toInt() to py.toInt()
    }
}
