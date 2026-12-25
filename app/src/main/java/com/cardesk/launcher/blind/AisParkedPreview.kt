package com.cardesk.launcher.blind

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import com.cardesk.launcher.vehicle.leap.LeapLink

/** Worker-side adapter. Caller owns both surfaces and must invalidate them on focus loss.
 * No automatic entry, permission grant, connection, or fallback to a shell relay. */
internal object AisParkedPreview {
    private const val VENDOR = "ca7816aa80efdf252baf8bbcddb0411d7297f03878afe6559acced8162b1738c"
    fun run(context: Context, confirmedC11: Boolean, lease: AisSession.Lease,
            left: Surface, right: Surface, deadline: Long,
            foreground: () -> Boolean, withdraw: () -> Unit): AisSession.End {
        val fp = Build.FINGERPRINT
        if (!confirmedC11 || !foreground() || left === right ||
            AisWire.remaining(deadline, SystemClock.elapsedRealtime()) == null ||
            BlindSourcePlan.observeFirmware(Build.VERSION.SDK_INT, fp, Build.VERSION.INCREMENTAL,
                Build.SUPPORTED_ABIS.toList()) != BlindSourcePlan.FirmwareObservation.AIS_CANDIDATE
        ) return AisSession.End.BLOCKED
        val link = LeapLink.link() ?: return AisSession.End.BLOCKED
        if (link.shell("getprop ro.build.fingerprint", 2000L).trim() != fp ||
            !Regex(VENDOR + "\\s+/vendor/lib64/libuhab\\.so").matches(
                link.shell("sha256sum /vendor/lib64/libuhab.so", 2000L).trim())
        ) return AisSession.End.BLOCKED
        // The original click owns the deadline, including the read-only preflight.
        fun active() = foreground() && left.isValid && right.isValid &&
            LeapLink.link() === link && SystemClock.elapsedRealtime() < deadline &&
            Settings.Global.getString(context.contentResolver, "driverecord_state") == "0"

        if (!active()) return AisSession.End.BLOCKED
        val bitmap = Bitmap.createBitmap(AisFrames.WIDTH, AisFrames.HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            return AisRemote(context.applicationContext, lease).run(deadline, ::active, withdraw) { camera, pixels ->
                bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val target = if (camera == BlindSourcePlan.CAMERA_LEFT) left else right
                val canvas = target.lockCanvas(null)
                try {
                    canvas.drawColor(Color.BLACK)
                    if (active() && lease.parkedAndClear()) {
                        val w = minOf(canvas.width, canvas.height * 4 / 3)
                        val h = w * 3 / 4
                        val x = (canvas.width - w) / 2
                        val y = (canvas.height - h) / 2
                        canvas.drawBitmap(bitmap, null, Rect(x, y, x+w, y+h), null)
                    }
                } finally { target.unlockCanvasAndPost(canvas) }
            }
        } finally { bitmap.recycle() }
    }
}
