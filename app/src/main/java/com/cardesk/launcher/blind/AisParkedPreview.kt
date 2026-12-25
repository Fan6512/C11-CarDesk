package com.cardesk.launcher.blind

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SharedMemory
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import com.cardesk.launcher.vehicle.leap.LeapLink
import com.leaplay.blindassistant.LegacyAisNative
import java.io.File
import java.nio.ByteBuffer

/** Worker-side adapter. Caller owns both surfaces and must invalidate them on focus loss.
 * No automatic entry, permission grant, connection, or fallback to a shell relay. */
internal object AisParkedPreview {
    private const val VENDOR = "ca7816aa80efdf252baf8bbcddb0411d7297f03878afe6559acced8162b1738c"
    private val native = object : AisSession.Engine {
        override fun create() = LegacyAisNative.nativeCreate()
        override fun status(handle: Long) = LegacyAisNative.nativeStatus(handle)
        override fun read(handle: Long, index: Int, receive: (Int, ByteBuffer) -> Unit) =
            LegacyAisNative.nativeRead(handle, index) { channel, bytes -> receive(channel, bytes) }
        override fun close(handle: Long) = LegacyAisNative.nativeClose(handle)
    }

    fun run(context: Context, confirmedC11: Boolean, lease: AisSession.Lease,
            left: Surface, right: Surface, foreground: () -> Boolean): AisSession.End {
        val fp = Build.FINGERPRINT
        if (!confirmedC11 || !foreground() || left === right ||
            BlindSourcePlan.observeFirmware(Build.VERSION.SDK_INT, fp, Build.VERSION.INCREMENTAL,
                Build.SUPPORTED_ABIS.toList()) != BlindSourcePlan.FirmwareObservation.AIS_CANDIDATE
        ) return AisSession.End.BLOCKED
        val link = LeapLink.link() ?: return AisSession.End.BLOCKED
        if (link.shell("getprop ro.build.fingerprint", 2000L).trim() != fp ||
            !Regex(VENDOR + "\\s+/vendor/lib64/libuhab\\.so").matches(
                link.shell("sha256sum /vendor/lib64/libuhab.so", 2000L).trim())
        ) return AisSession.End.BLOCKED
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        fun active() = foreground() && left.isValid && right.isValid &&
            LeapLink.link() === link && SystemClock.elapsedRealtime() < deadline &&
            Settings.Global.getString(context.contentResolver, "driverecord_state") == "0"

        if (!active()) return AisSession.End.BLOCKED
        try {
            LegacyAisNative.load()
        } catch (_: UnsatisfiedLinkError) {
            return AisSession.End.BLOCKED
        }
        val session = AisSession(File(context.noBackupFilesDir, "ais.pending"), native)
        return SharedMemory.create("C11-AIS", AisFrames.BYTES).use { memory ->
            val write = memory.mapReadWrite()
            try {
                val read = memory.mapReadOnly()
                try {
                    val bitmap = Bitmap.createBitmap(AisFrames.WIDTH, AisFrames.HEIGHT, Bitmap.Config.ARGB_8888)
                    try {
                        session.run(lease, AisFrames(write, read), ::active) { index, pixels ->
                            bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                            val target = if (AisFrames.logicalCamera(index) == BlindSourcePlan.CAMERA_LEFT) left else right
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
                } finally { SharedMemory.unmap(read) }
            } finally { SharedMemory.unmap(write) }
        }
    }
}
