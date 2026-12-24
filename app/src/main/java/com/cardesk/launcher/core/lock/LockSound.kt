package com.cardesk.launcher.core.lock

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.MusicSessionTracker
import java.io.File

/**
 * 锁车音效（P3）。
 *
 * ## 判据：**锁车 + 下电**，两个都要
 *
 * - 锁车状态：`Settings.Global` 依次试 [KEYS] 三个键（这台车哪个有值就用哪个），
 *   值 `1` = 已锁；
 * - 是否真下电：`leap_screen_state`，`1` = 下电。
 *
 * 只看锁车会误响：**行车落锁**的时候车机根本没过电，门在 20km/h 就锁上了，
 * 那时「欢迎下次乘坐」一响，全车人都听见了（原版踩过这个坑，注释里写得很清楚）。
 *
 * ## 动作链
 *
 * 暂停第三方播放 → 提媒体音量到设定百分比 → 播 mp3 → 播完还原音量。
 *
 * ## 为什么音量必须还原
 *
 * 不还原的下次上车就是**满音量开音乐**，耳朵会炸。所以：
 * - 记下原始档位（[savedVolume]）；
 * - 播完 / 异常 / 被中断，三条路都走 [restoreVolume]；
 * - 音量在原位上再 +1 档的余量也要还原（`restoreVolume` 用记下来的绝对档位）。
 */
object LockSound {

    /** 锁车状态的三个候选键（原版 `LockWatcher.KEYS` 的顺序）。 */
    val KEYS = arrayOf("strCarVehicleLock", "strCarLockSts", "strCarLockStatus")

    /** 下电状态键。 */
    const val SLEEP_KEY = "leap_screen_state"

    /** 轮询周期（毫秒）。 */
    private const val POLL_MS = 1_500L

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var app: Context? = null

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var lastLocked = 0

    @Volatile
    private var firedAt = 0L

    /** 我们暂停过第三方音乐（开门时要恢复）。 */
    @Volatile
    private var pausedByUs = false

    @Volatile
    private var savedVolume = -1

    @Volatile
    private var player: MediaPlayer? = null

    /** 状态：锁车值 / 电源值 / 最近一次动作。 */
    @Volatile
    var lockValue: Int = -1
        private set

    @Volatile
    var sleepValue: String = ""
        private set

    @Volatile
    var lastAction: String = "未开始"
        private set

    fun install(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        sync(ctx)
    }

    /** 按开关启停轮询。 */
    fun sync(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        val prefs = Prefs(ctx)
        val want = prefs.leapLockSoundOn
        if (want && !running) start(ctx) else if (!want && running) stop()
    }

    private fun start(context: Context) {
        running = true
        // 起点：当前状态。开机时已经锁着不能算「刚锁上」。
        lastLocked = readLock(context)
        lockValue = lastLocked
        val t = Thread({
            while (running) {
                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    break
                }
                val ctx = app ?: continue
                tick(ctx)
            }
            thread = null
        }, "leap-lock-sound")
        t.isDaemon = true
        thread = t
        t.start()
        Logx.i(LogTags.VEHICLE, "锁车音效：监听启动", "locked" to lastLocked)
    }

    private fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        lastAction = "未开启"
    }

    /** 一轮判定。 */
    private fun tick(context: Context) {
        val prefs = Prefs(context)
        if (!prefs.leapLockSoundOn) return
        val locked = readLock(context)
        lockValue = locked
        sleepValue = readSleep(context)

        // 解锁：恢复我们暂停过的音乐
        if (lastLocked == 1 && locked == 0) {
            lastLocked = locked
            if (prefs.leapLockResume && pausedByUs) {
                pausedByUs = false
                runCatching {
                    if (MusicController.get().track?.playing != true) {
                        MusicSessionTracker.get().playPause("锁车恢复")
                    }
                }
                lastAction = "开门恢复播放"
                Logx.i(LogTags.VEHICLE, "锁车音效：开门恢复播放")
            }
            return
        }

        if (lastLocked == 0 && locked == 1) {
            lastLocked = locked
            // 只有**下电**才算锁车（行车落锁不响）
            if (sleepValue != "1") {
                lastAction = "锁车但未下电（行车落锁），不响"
                Logx.i(LogTags.VEHICLE, "锁车音效：未下电，跳过", "sleep" to sleepValue)
                return
            }
            val minute = nowMinute()
            if (!inWindow(minute, prefs.leapLockFromMin, prefs.leapLockToMin)) {
                lastAction = "不在允许时段（$minute 分）"
                Logx.i(LogTags.VEHICLE, "锁车音效：时段外", "min" to minute)
                return
            }
            // 同一件事不重复响：60 秒内只响一次
            if (System.currentTimeMillis() - firedAt < 60_000L) return
            firedAt = System.currentTimeMillis()
            if (prefs.leapLockOnce) {
                prefs.leapLockSoundOn = false
                lastAction = "已响一次，自动关闭"
            }
            play(context, prefs)
            return
        }
        lastLocked = locked
    }

    /** 播一次（暂停音乐 → 提音量 → 播 → 还原）。 */
    fun play(context: Context, prefs: Prefs) {
        val path = prefs.leapLockSoundPath
        if (path.isEmpty()) {
            lastAction = "没有选择音频文件"
            Logx.w(LogTags.VEHICLE, "锁车音效：没有音频文件")
            return
        }
        val file = File(path)
        if (!file.exists()) {
            lastAction = "音频文件不存在：$path"
            Logx.w(LogTags.VEHICLE, "锁车音效：文件不存在", "path" to path)
            return
        }
        if (!lastAction.startsWith("已响一次")) lastAction = "准备播放"
        // 暂停第三方
        if (prefs.leapLockPause) {
            runCatching {
                if (MusicController.get().track?.playing == true) {
                    MusicSessionTracker.get().playPause("锁车")
                    pausedByUs = true
                }
            }
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = (max * prefs.leapLockSoundVol / 100f).toInt().coerceIn(1, max)
            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
            Logx.i(LogTags.VEHICLE, "锁车音效：音量", "from" to savedVolume, "to" to target, "max" to max)
        }
        main.post {
            releasePlayer()
            val mp = runCatching {
                MediaPlayer().apply {
                    setAudioStreamType(AudioManager.STREAM_MUSIC)
                    setDataSource(path)
                    prepare()
                    setOnCompletionListener {
                        releasePlayer()
                        restoreVolume(context)
                        lastAction = "已播放"
                        Logx.i(LogTags.VEHICLE, "锁车音效：播完")
                    }
                    setOnErrorListener { _, what, extra ->
                        releasePlayer()
                        restoreVolume(context)
                        lastAction = "播放失败（$what/$extra）"
                        Logx.w(LogTags.VEHICLE, "锁车音效：播放失败", "what" to what, "extra" to extra)
                        true
                    }
                    start()
                }
            }.getOrElse {
                restoreVolume(context)
                lastAction = "播放器错误：${it.message}"
                Logx.w(LogTags.VEHICLE, "锁车音效：播放器异常", it)
                null
            }
            player = mp
            // 保险：音频 15 秒还没结束就强制还原（防止某些 mp3 不回调 completion）
            main.postDelayed({ if (player != null) { releasePlayer(); restoreVolume(context) } }, 15_000)
        }
    }

    /** 试听（设置页按钮，不暂停音乐、不动音量）。 */
    fun audition(context: Context): String {
        val prefs = Prefs(context)
        val path = prefs.leapLockSoundPath
        if (path.isEmpty()) return "先选一个音频文件"
        if (!File(path).exists()) return "文件不存在"
        main.post {
            releasePlayer()
            player = runCatching {
                MediaPlayer().apply {
                    setAudioStreamType(AudioManager.STREAM_MUSIC)
                    setDataSource(path)
                    prepare()
                    setOnCompletionListener { releasePlayer() }
                    start()
                }
            }.getOrNull()
        }
        return "正在试听"
    }

    /** 还原音量（幂等）。 */
    private fun restoreVolume(context: Context) {
        val saved = savedVolume
        savedVolume = -1
        if (saved < 0) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0) }
        Logx.i(LogTags.VEHICLE, "锁车音效：音量已还原", "to" to saved)
    }

    private fun releasePlayer() {
        val p = player ?: return
        player = null
        runCatching { if (p.isPlaying) p.stop() }
        runCatching { p.release() }
    }

    // ------------------------------------------------------------------ 读

    /** 锁车状态：三个键里第一个有值的（`1` = 已锁）。 */
    fun readLock(context: Context): Int {
        for (key in KEYS) {
            val raw = runCatching { Settings.Global.getString(context.contentResolver, key) }
                .getOrNull()?.trim()
            if (raw.isNullOrEmpty()) continue
            raw.toIntOrNull()?.let { return it }
        }
        return -1
    }

    fun readSleep(context: Context): String =
        runCatching { Settings.Global.getString(context.contentResolver, SLEEP_KEY) }.getOrNull()?.trim()
            ?: ""

    /** 当前分钟数。 */
    private fun nowMinute(): Int {
        val cal = java.util.Calendar.getInstance()
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    }

    /** 是否在允许时段内（起止相同 = 全天）。 */
    fun inWindow(minute: Int, from: Int, to: Int): Boolean {
        if (from == to) return true
        return if (from < to) minute in from until to else minute >= from || minute < to
    }

    /** 状态一行。 */
    fun statusLine(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.leapLockSoundOn) return "未开启"
        val lock = readLock(context)
        return "锁车值 $lock · 电源 ${readSleep(context).ifEmpty { "?" }} · $lastAction"
    }

    // ------------------------------------------------------------------ 选音频

    /** 常见音频目录。 */
    private val AUDIO_DIRS = listOf("Music", "Download", "CarDesk", "music", "Movies")

    /** 扫一遍设备上的音频文件（设置页「选择音频」弹窗用）。 */
    fun scanAudio(): List<File> {
        val roots = listOf(
            android.os.Environment.getExternalStorageDirectory(),
            File("/storage/emulated/0"),
            File("/mnt/usb_storage"),
        )
        val out = LinkedHashSet<File>()
        for (root in roots) {
            if (!root.exists()) continue
            for (name in AUDIO_DIRS) {
                val dir = File(root, name)
                if (!dir.isDirectory) continue
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.length() > 1024 && isAudio(f)) out.add(f)
                }
            }
            if (out.size >= 60) break
        }
        return out.toList()
    }

    private fun isAudio(f: File): Boolean {
        val n = f.name.lowercase()
        return n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".ogg") || n.endsWith(".m4a")
    }
}
