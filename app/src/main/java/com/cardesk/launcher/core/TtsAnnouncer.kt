package com.cardesk.launcher.core

import android.content.Context
import android.speech.tts.TextToSpeech
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.Locale

/**
 * 自动任务的「语音播报」动作（2.0.23，对应车友那套 `vflow.action.tts`）。
 *
 * 设计取向：
 * - **初始化很慢**（车机上的 TTS 引擎第一次 bind 要几百毫秒到数秒），所以只在第一次真的
 *   要用的时候才 `TextToSpeech(context)`，不在桌面启动路径上加负担；
 * - 初始化是异步的，回调到之前来的播报请求**排队**（最多留 [QUEUE_MAX] 条，多了丢最旧的），
 *   不能因为「引擎还没好」就把「请带钥匙」这种提醒吃掉；
 * - 车机没装 TTS 引擎时 `status` 会是 ERROR，此后所有请求直接静默丢弃 —— 自动任务里
 *   一条播报动作不能把整条任务链搞崩。
 *
 * 线程：调用方可能在任意线程（自动任务在后台采样线程上跑），内部切到主线程做 TTS 调用。
 */
object TtsAnnouncer {

    /** 初始化完成前最多排队的播报条数。 */
    private const val QUEUE_MAX = 4

    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private var initializing = false
    private val pending = ArrayDeque<String>()

    /** 播报一段文字（空白直接忽略）。 */
    fun speak(context: Context, text: String) {
        val msg = text.trim()
        if (msg.isEmpty()) return
        val app = context.applicationContext

        if (failed) {
            Logx.d(LogTags.TASK, "TTS 不可用，跳过播报", "text" to msg)
            return
        }
        if (ready) {
            utter(msg)
            return
        }
        synchronized(this) {
            if (pending.size >= QUEUE_MAX) pending.removeFirst()
            pending.addLast(msg)
            if (initializing) return
            initializing = true
        }
        Logx.i(LogTags.TASK, "TTS 首次初始化", "text" to msg)
        val engine = TextToSpeech(app) { status ->
            if (status != TextToSpeech.SUCCESS) {
                failed = true
                synchronize { pending.clear() }
                Logx.w(LogTags.TASK, "TTS 初始化失败，后续播报静默跳过", "status" to status)
                return@TextToSpeech
            }
            // 中文包未必装了，装不上就用手上默认语言，别因此不播
            runCatching { tts?.language = Locale.SIMPLIFIED_CHINESE }
                .onFailure { Logx.w(LogTags.TASK, "TTS 设置中文失败，用默认语音", it) }
            val queued = synchronize {
                val copy = pending.toList()
                pending.clear()
                copy
            }
            ready = true
            Logx.i(LogTags.TASK, "TTS 就绪", "queued" to queued.size)
            queued.forEach { utter(it) }
        }
        tts = engine
        // 极端情况下上面那个回调可能在构造返回前就同步跑完了（那时 tts 还是 null），
        // 这里补一次语言设置，保证中文语音照样生效。
        if (ready) runCatching { engine.language = Locale.SIMPLIFIED_CHINESE }
    }

    /** 停下来（桌面被替换/退出时可调，目前只在测试与诊断里用）。 */
    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
        initializing = false
        synchronize { pending.clear() }
    }

    private fun utter(text: String) {
        val engine = tts
        if (engine == null) {
            synchronize { if (pending.size < QUEUE_MAX) pending.addLast(text) }
            return
        }
        runCatching {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "task-${System.nanoTime()}")
        }.onFailure { Logx.w(LogTags.TASK, "TTS 播报异常", it, "text" to text) }
    }

    private inline fun <T> synchronize(block: () -> T): T = synchronized(this, block)
}
