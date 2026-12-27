package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Global local-request/key hold. Window evidence is sampled separately for *the actual center display*. */
object OemPanelGuard {
    private const val REQUEST_HOLD_MS = 25_000L
    private const val KEY_PROBE_MS = 800L
    private val evidence = OemPanelKeyEvidence()
    @Volatile private var holdUntil = 0L
    @Volatile var lastDetail: String = "未探测"
        private set
    internal data class Reading(val value: Int?, val at: Long)
    private var lastRead: Reading? = null
    private val providerLock = Any()

    /** Worker thread only. The separate lock never blocks shouldYield(), notePanelRequest() or the UI. */
    internal fun readKey(context: Context): Reading = synchronized(providerLock) {
        val now = SystemClock.elapsedRealtime()
        lastRead?.takeIf { now - it.at < KEY_PROBE_MS } ?: Reading(runCatching {
            Settings.Global.getInt(context.contentResolver, LeapSpec.ST_AC_PANEL)
        }.getOrNull(), now).also { lastRead = it }
    }
    /** Called only after the map generation and sampling deadline pass on the UI thread. */
    @Synchronized internal fun acceptKey(read: Reading) {
        val previous = evidence.value
        if (evidence.observe(read.value, read.at)) {
            holdUntil = maxOf(holdUntil, read.at + REQUEST_HOLD_MS)
            lastDetail = "原车面板键上升沿"
        } else if (read.value == null) lastDetail = "面板键未知（不视为关闭）"
        else if (previous != null && previous != 0 && evidence.value == 0) lastDetail = "面板键归零（窗口仍须独立确认）"
    }
    @Synchronized fun notePanelRequest(holdMs: Long = REQUEST_HOLD_MS) {
        holdUntil = maxOf(holdUntil, SystemClock.elapsedRealtime() + holdMs)
        lastDetail = "本地请求原车面板"
    }
    @Synchronized fun shouldYield(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return now < holdUntil || evidence.holds(now)
    }
    @Synchronized fun statusLine() = "面板本地让位：" + (if (shouldYield()) "是" else "否") +
        "（" + lastDetail + "） · 键=" + (if (evidence.unknown) "未知" else evidence.value)
}
