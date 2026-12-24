package com.cardesk.launcher.core.media

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 媒体音量控制（快捷面板「媒体音量」滑杆）。
 *
 * ## 2.0.79：回归最朴素的安卓音量接口
 *
 * 读 `AudioManager.getStreamVolume(STREAM_MUSIC)` / `getStreamMaxVolume`，
 * 写 `setStreamVolume(STREAM_MUSIC, 档位, 0)`，写完当场回读校验。
 *
 * 之前那套「`adjustStreamVolume` 不动就带 FLAG_SHOW_UI 重写 → shell 发音量键 →
 * SOME/IP 7001 帧」的多级兜底全部撤掉：每多一层兜底就多一段异步延迟，
 * 滑块在延迟里被轮询打回旧值，表现就是「拖不动」。现在一次同步调用就结束。
 *
 * - 写失败（SecurityException 等）→ [writeFailed] = true，滑杆画只读 + `›`；
 * - 外部改音量（方向盘按键 / 语音）由 [watch] 推送 + 面板 700ms 轮询同步。
 */
class VolumeControl(context: Context) {

    enum class Capability {
        /** 能读能写。 */
        OK,

        /** 写失败（被外部接管 / 没权限）：只读 + 跳系统设置。 */
        READONLY,

        /** 连读都读不到（没有 AudioManager / max = 0）。 */
        MISSING,
    }

    /** 一次回读的快照。[max] 为 0 时其余字段无意义。 */
    data class Level(val level: Int, val max: Int, val muted: Boolean, val external: Boolean = false) {
        /** 0…1，UI 画轨道用。 */
        val fraction: Float get() = if (max <= 0) 0f else (level.toFloat() / max).coerceIn(0f, 1f)
    }

    private val app: Context = context.applicationContext
    private val am: AudioManager? = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** 上一次写入是否确实没生效。 */
    @Volatile
    var writeFailed: Boolean = false
        private set

    /** 清掉「写失败」标记，让滑杆重新可拖。 */
    fun resetWriteFailed() {
        writeFailed = false
    }

    /** 读当前媒体音量；读不到返回 null（不是 0 —— 0 是「静音」，两件事）。 */
    fun level(): Level? {
        val a = am ?: return null
        return runCatching {
            val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return null
            val cur = a.getStreamVolume(AudioManager.STREAM_MUSIC)
            val muted = if (Build.VERSION.SDK_INT >= 23) {
                runCatching { a.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
            } else {
                false
            }
            Level(cur, max, muted)
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "读媒体音量失败", it) }.getOrNull()
    }

    /** 能力：读不到 → MISSING；写过没生效 → READONLY；其余 OK。 */
    fun capability(): Capability = when {
        level() == null -> Capability.MISSING
        writeFailed -> Capability.READONLY
        else -> Capability.OK
    }

    /** 步进一档（+1 / -1），返回回读后的新值。 */
    fun step(direction: Int): Level? {
        val a = am ?: return null
        val before = level() ?: return null
        val wrote = runCatching {
            a.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                0,
            )
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "adjustStreamVolume 失败", it) }.isSuccess
        val after = level() ?: return null
        writeFailed = !wrote || after.level == before.level
        return after
    }

    /** 静音开关。 */
    fun toggleMute(): Level? {
        val a = am ?: return null
        val wrote = runCatching {
            if (Build.VERSION.SDK_INT >= 23) {
                a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
            } else {
                @Suppress("DEPRECATION")
                a.setStreamMute(AudioManager.STREAM_MUSIC, !(level()?.muted ?: false))
            }
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "切换静音失败", it) }.isSuccess
        writeFailed = !wrote
        return level()
    }

    /**
     * 按 0…1 的比例设置媒体音量（滑杆拖动时用）。
     *
     * 直接换算成 `STREAM_MUSIC` 的整数档位，调一次 `setStreamVolume(..., 0)`；
     * 静音状态下拖动会先取消静音（和系统音量条一致）。写完立刻回读，对不上才判失败。
     */
    fun setFraction(fraction: Float): Level? {
        val a = am ?: return null
        val cur = level() ?: return null
        if (cur.max <= 0) return cur
        val target = Math.round(fraction.coerceIn(0f, 1f) * cur.max)
        if (target == cur.level && !(cur.muted && target > 0)) {
            writeFailed = false
            return cur
        }
        val wrote = runCatching {
            if (cur.muted && target > 0 && Build.VERSION.SDK_INT >= 23) {
                a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            a.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "设置媒体音量失败", it) }.isSuccess
        val after = level() ?: return null
        writeFailed = !wrote || after.level != target
        Logx.event(
            LogTags.QUICK_PANEL, if (writeFailed) "媒体音量写入失败" else "媒体音量已写入",
            "target" to target, "after" to after.level, "max" to after.max,
        )
        return after
    }

    /** 兼容旧调用：写入现在是同步直连，没有静默窗。 */
    fun inQuietWindow(now: Long = SystemClock.elapsedRealtime()): Boolean = false

    // ------------------------------------------------------------------ 变化推送

    private var watcher: ContentObserver? = null

    /**
     * 订阅「音量被别处改了」（方向盘音量键 / 语音）。
     *
     * `AudioService` 改音量一定写回 `Settings.System`，观察这张表即可同步；
     * 键名随音频设备变（扬声器 / 蓝牙），所以整表监听。失败时面板仍有 700ms 轮询兜底。
     */
    fun watch(onChange: () -> Unit): Boolean {
        if (watcher != null) return true
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChange()
            }
        }
        return runCatching {
            app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, obs)
            watcher = obs
            true
        }.onFailure { Logx.w(LogTags.QUICK_PANEL, "注册音量变化观察失败（保留轮询兜底）", it) }
            .getOrDefault(false)
    }

    /** 退订（面板摘层时调）。 */
    fun unwatch() {
        val obs = watcher ?: return
        watcher = null
        runCatching { app.contentResolver.unregisterContentObserver(obs) }
    }

    companion object {
        const val QUIET_MS = 0L

        /** 面板可见时的轮询间隔。 */
        const val POLL_MS = 700L
    }
}
