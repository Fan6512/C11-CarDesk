package com.cardesk.launcher.core.voice

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.MusicSessionTracker
import com.cardesk.launcher.core.wheel.WheelDeliver
import com.cardesk.launcher.core.wheel.WheelProtocol
import com.cardesk.launcher.vehicle.leap.LeapLink
import java.util.Collections

/**
 * 语音流转的**总机**（P2）。
 *
 * ## 两条输入合成一条流
 *
 * ```
 * 广播（5 条 action）─┐
 *                    ├─→ 原文 → 清洗 → 判意图 → 执行
 * logcat（4 条正则）─┘
 * ```
 *
 * 两条会**同时**给出同一句（广播有壳、日志有原文），所以最后有一道
 * 「同文 2.5 秒去重」—— 没有它，一句「下一首」会被执行两遍。
 *
 * ## 为什么不申请录音权限
 *
 * 语音识别是**车机自己在做**（零听 / 讯飞），我们只是把结果接过来办事。
 * 不抢麦克风、不申请 `RECORD_AUDIO`、不弹录音授权 —— 这是原版最重要的取舍，
 * 也是它能在原厂系统上跑起来的原因。
 *
 * ## logcat 那条路的代价
 *
 * `READ_LOGS` 是 `signature|development` 权限，只能 `adb shell pm grant` 给。
 * 拿不到时日志通道自动降级成「只走广播」，设置页那行会直接说清楚。
 */
object VoiceRuntime {

    /** 设置页「最近一条语音」的存储键。 */
    const val KEY_DIAG_LAST = "leap_voice_last"

    /** 同文去重窗口（毫秒）：广播和日志几乎同时到达。 */
    private const val DEDUPE_MS = 2_500L

    /** 日志轮询周期（毫秒）。 */
    private const val LOG_POLL_MS = 1_800L

    /** 单轮抓多少行。 */
    private const val LOG_TAIL = 160

    /** 记住最近多少条日志原文（去重用）。 */
    private const val SEEN_MAX = 240

    @Volatile
    private var app: Context? = null

    @Volatile
    private var receiver: android.content.BroadcastReceiver? = null

    @Volatile
    private var logThread: Thread? = null

    @Volatile
    private var logRunning = false

    @Volatile
    var rxCount: Int = 0
        private set

    @Volatile
    var lastText: String = ""
        private set

    @Volatile
    var lastResult: String = "未开始"
        private set

    /** 日志通道状态：`未开启` / `不可用（请检查手动 ADB 连接）` / `已连`。 */
    @Volatile
    var logState: String = "未开启"
        private set

    /** 最近一条 30402（导航目的地）原文，设置页那行读它。 */
    @Volatile
    var lastDest: String = ""
        private set

    private var lastAt = 0L

    private var lastKey = ""

    private val seen: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet<String>())

    // ------------------------------------------------------------------ 安装

    /** 幂等安装：动态注册广播 + （按需）起日志线程。 */
    fun install(context: Context) {
        val ctx = context.applicationContext ?: context
        app = ctx
        if (receiver == null) {
            synchronized(this) {
                if (receiver == null) {
                    val filter = IntentFilter().apply {
                        VoiceProtocol.ACTIONS.forEach { addAction(it) }
                        priority = 1000
                    }
                    val r = com.cardesk.launcher.ui.VoiceReceiver()
                    runCatching { ctx.registerReceiver(r, filter) }
                        .onSuccess {
                            receiver = r
                            Logx.i(LogTags.KEYS, "语音流转：广播已注册")
                        }
                        .onFailure { Logx.w(LogTags.KEYS, "语音流转：广播注册失败", it) }
                }
            }
        }
        syncLog()
    }

    fun isRegistered(): Boolean = receiver != null

    /** 开关变化：启停日志线程。 */

    @Synchronized
    fun syncLog() {
        val ctx = app ?: return
        val prefs = Prefs(ctx)
        val want = prefs.leapVoiceOn && prefs.leapVoiceLog
        if (want && !logRunning) startLog() else if (!want && logRunning) stopLog()
        if (!want) logState = if (prefs.leapVoiceOn) "未开启" else "总开关关闭"
    }

    // ------------------------------------------------------------------ 输入

    /** 广播入口。 */
    fun onIntent(context: Context, intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        if (!VoiceProtocol.ACTIONS.contains(action)) return
        val ctx = context.applicationContext ?: context
        app = ctx
        val prefs = Prefs(ctx)
        if (!prefs.leapVoiceOn) return
        val text = textOfExtras(intent.extras)
        if (text.isEmpty()) {
            Logx.d(LogTags.KEYS, "语音流转：广播没有原文", "action" to action)
            return
        }
        Logx.i(LogTags.KEYS, "语音流转：收到广播", "action" to action)
        handle(app ?: ctx, text, "广播")
    }

    /** 从 extras 里挖原文（值可能是 JSON 字符串，也可能直接是纯文本）。 */
    private fun textOfExtras(bundle: Bundle?): String {
        if (bundle == null) return ""
        // 先找明显是正文的键
        for (key in VoiceProtocol.TEXT_KEYS) {
            val raw = bundle.get(key) ?: continue
            val text = when (raw) {
                is String -> if (raw.length <= 16384) VoiceProtocol.textOf(raw) else ""
                else -> ""
            }
            val cleaned = VoiceProtocol.clean(text)
            if (cleaned.isNotEmpty()) return cleaned
        }
        // 再扫一遍全部字符串
        for (key in bundle.keySet()) {
            val raw = bundle.get(key)
            if (raw is String && raw.length in 2..400) {
                val text = VoiceProtocol.clean(VoiceProtocol.textOf(raw))
                if (text.isNotEmpty() && text.any { it.code in 0x4E00..0x9FFF }) return text
            }
        }
        return ""
    }

    /**
     * 处理一句原文。
     *
     * @param source 广播 / 日志（只用于日志）
     */
    fun handle(context: Context, text: String, source: String) {
        val ctx = context.applicationContext ?: context
        val prefs = Prefs(ctx)
        if (!prefs.leapVoiceOn) return
        val cleaned = VoiceProtocol.clean(text)
        if (cleaned.isEmpty() || cleaned.length > 1024) return

        // 同文去重（广播 + 日志会给两遍）
        val now = SystemClock.uptimeMillis()
        synchronized(seen) {
            if (cleaned == lastKey && now - lastAt <= DEDUPE_MS) return
            lastKey = cleaned
            lastAt = now
            lastText = cleaned
            rxCount++
        }

        val cmd = VoiceProtocol.classify(cleaned, prefs.leapVoiceNavGuide, prefs.leapVoiceSongGuide)
        if (cmd.kind == VoiceProtocol.Kind.NONE) {
            lastResult = "未处理 · $cleaned"
            prefs.setStringValue(KEY_DIAG_LAST, "未处理")
            Logx.i(LogTags.KEYS, "语音流转：未处理", "text" to cleaned, "src" to source)
            return
        }

        val enabled = when (cmd.kind) {
            VoiceProtocol.Kind.NAV, VoiceProtocol.Kind.NAV_HOME,
            VoiceProtocol.Kind.NAV_COMPANY, VoiceProtocol.Kind.EXIT_NAV -> prefs.leapVoiceNav
            VoiceProtocol.Kind.SONG -> prefs.leapVoiceSong
            else -> true
        }
        val outcome = execute(ctx, prefs, cmd)
        lastResult = VoiceProtocol.kindName(cmd.kind) + " · " + outcome
        prefs.setStringValue(KEY_DIAG_LAST, VoiceProtocol.kindName(cmd.kind))
        Logx.i(
            LogTags.KEYS, "语音流转：已执行",
            "text" to cleaned, "kind" to cmd.kind.name, "arg" to cmd.arg, "out" to outcome, "src" to source,
        )
        // 说完话就开一个拦截窗口（P4）：20 秒内原车音乐/地图被拉起来就退回。
        if (enabled && prefs.leapShieldOn) com.cardesk.launcher.core.a11y.LeapA11y.openWindow(ctx, prefs.leapShieldWindowSec)
    }

    /** 执行一条意图。 */
    private fun execute(context: Context, prefs: Prefs, cmd: VoiceProtocol.Command): String = when (cmd.kind) {
        VoiceProtocol.Kind.NEXT -> deliver(context, prefs, WheelProtocol.Act.NEXT)
        VoiceProtocol.Kind.PREV -> deliver(context, prefs, WheelProtocol.Act.PREV)
        VoiceProtocol.Kind.PAUSE -> {
            val playing = MusicController.get().track?.playing == true
            if (playing) {
                MusicSessionTracker.get().playPause("语音")
                "已暂停"
            } else {
                "本来就没在放"
            }
        }
        VoiceProtocol.Kind.RESUME -> {
            val playing = MusicController.get().track?.playing == true
            if (playing) {
                "已经在放"
            } else {
                MusicSessionTracker.get().playPause("语音")
                "已继续"
            }
        }
        VoiceProtocol.Kind.SONG -> {
            if (!prefs.leapVoiceSong) "点歌开关未开" else LeapSongSearch.search(context, prefs, cmd.arg)
        }
        VoiceProtocol.Kind.NAV -> {
            if (!prefs.leapVoiceNav) {
                "导航开关未开"
            } else {
                lastDest = cmd.arg
                LeapMap.go(context, cmd.arg, prefs)
            }
        }
        VoiceProtocol.Kind.NAV_HOME -> {
            if (!prefs.leapVoiceNav) "导航开关未开" else LeapMap.goFavorite(context, true, prefs)
        }
        VoiceProtocol.Kind.NAV_COMPANY -> {
            if (!prefs.leapVoiceNav) "导航开关未开" else LeapMap.goFavorite(context, false, prefs)
        }
        VoiceProtocol.Kind.EXIT_NAV -> if (!prefs.leapVoiceNav) "导航开关未开" else if (LeapMap.exitStockNav(context)) "已让原车导航静音" else "退出失败"
        VoiceProtocol.Kind.NONE -> "未处理"
    }

    private fun deliver(context: Context, prefs: Prefs, act: WheelProtocol.Act): String {
        val r = WheelDeliver.deliver(context, act, prefs.leapWheelMode, WheelDeliver.bypassSet(prefs))
        return WheelProtocol.nameOf(act) + " · " + r.path
    }

    // ------------------------------------------------------------------ 日志通道

    private fun startLog() {
        val ctx = app ?: return
        logRunning = true
        logState = "连接中…"
        val t = Thread({ logLoop(ctx) }, "leap-voice-log")
        t.isDaemon = true
        logThread = t
        t.start()
        Logx.i(LogTags.KEYS, "语音流转：日志通道启动")
    }

    private fun stopLog() {
        logRunning = false
        logThread?.interrupt()
        logThread = null
        logState = "未开启"
    }

    /**
     * 轮询 logcat。
     *
     * ## 为什么是「轮询 -d」而不是长连接
     *
     * 长连接要占一条 ADB 流，而 ADB 那条链路还要给车控写设置、给 360 搬屏用 ——
     * 长连接一断整条链路都要重来。`-d` 每 1.8 秒抓 160 行，开销小、失败也不影响别人。
     */
    private fun logLoop(context: Context) {
        var failures = 0
        var baseline = true
        var firstRead = true
        while (logRunning && logThread === Thread.currentThread()) {
            try {
                if (!firstRead) Thread.sleep(LOG_POLL_MS)
                firstRead = false
            } catch (_: InterruptedException) {
                break
            }
            if (!logRunning) break
            val prefs = Prefs(context)
            if (!prefs.leapVoiceOn || !prefs.leapVoiceLog) break
            val out = runCatching {
                LeapLink.shell(
                    "logcat -d -b all -v brief -t $LOG_TAIL -s " + VoiceProtocol.LOG_TAGS,
                    6_000,
                )
            }.getOrElse { "" }
            if (out.isBlank()) {
                baseline = true
                failures++
                if (failures == 2) {
                    logState = "不可用（请检查手动 ADB 连接）"
                    Logx.w(LogTags.KEYS, "语音流转：日志通道拿不到内容，只走广播")
                }
                continue
            }
            failures = 0
            logState = "已连"
            if (logThread !== Thread.currentThread()) break
            feedLog(context, prefs, out, baseline)
            baseline = false
        }
        synchronized(this) {
            if (logThread === Thread.currentThread()) logRunning = false
        }
    }

    /** 从一段 logcat 里挑出语音结果。 */
    private fun feedLog(context: Context, prefs: Prefs, dump: String, baseline: Boolean) {
        val custom = if (prefs.leapVoiceRegex.isEmpty()) null else runCatching {
            Regex(prefs.leapVoiceRegex)
        }.getOrElse {
            Logx.w(LogTags.KEYS, "语音流转：自定义正则无效", "regex" to prefs.leapVoiceRegex)
            null
        }
        for (line in dump.lineSequence()) {
            if (line.isBlank()) continue
            var payload: String? = null
            for (pattern in VoiceProtocol.LOG_PATTERNS) {
                val m = pattern.find(line) ?: continue
                payload = m.groupValues.getOrNull(1)
                if (!payload.isNullOrBlank()) break
            }
            if (payload.isNullOrBlank() && custom != null) {
                val m = custom.find(line)
                payload = m?.groupValues?.getOrNull(1)
            }
            if (payload.isNullOrBlank()) continue
            val text = VoiceProtocol.clean(VoiceProtocol.textOf(payload))
            if (text.isEmpty()) continue
            // Do not replay the log buffer on first connection/reconnection.
            if (!remember(payload) || baseline) continue
            if (logThread !== Thread.currentThread() || !prefs.leapVoiceLog) return
            handle(context, text, "日志")
        }
    }

    /** 记一条已处理的日志原文；重复的返回 false。 */
    private fun remember(key: String): Boolean {
        synchronized(seen) {
            if (seen.contains(key)) return false
            seen.add(key)
            if (seen.size > SEEN_MAX) {
                val it = seen.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return true
        }
    }

    // ------------------------------------------------------------------ 诊断

    /** 一句话状态（系统诊断页 / 设置页）。 */
    fun statusLine(context: Context): String {
        val prefs = Prefs(context)
        if (!prefs.leapVoiceOn) return "未开启"
        return "收 $rxCount 条 · 日志 $logState · 最近 " + lastResult
    }

    /** 设置页「试运行一句话」。 */
    fun test(context: Context, text: String): String {
        val ctx = context.applicationContext ?: context
        val prefs = Prefs(ctx)
        if (!prefs.leapVoiceOn) return "总开关未开"
        val cleaned = VoiceProtocol.clean(text)
        val cmd = VoiceProtocol.classify(cleaned, prefs.leapVoiceNavGuide, prefs.leapVoiceSongGuide)
        if (cmd.kind == VoiceProtocol.Kind.NONE) return "判定：未处理"
        val outcome = execute(ctx, prefs, cmd)
        return VoiceProtocol.kindName(cmd.kind) + " · " + outcome
    }

    fun reset() {
        lastText = ""
        lastResult = "未开始"
        rxCount = 0
        lastKey = ""
        lastAt = 0L
        synchronized(seen) { seen.clear() }
    }
}
