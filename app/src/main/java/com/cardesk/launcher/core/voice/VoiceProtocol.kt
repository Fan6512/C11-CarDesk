package com.cardesk.launcher.core.voice

import org.json.JSONArray
import org.json.JSONObject

/**
 * 零听（讯飞）语音结果的**解析与意图判定**（纯逻辑，可 JVM 单测）。
 *
 * ## 两条入口，同一套解析
 *
 * 1. **广播**（不需要任何权限）—— 车机把语音结果用下面这几条 action 发出来：
 *
 * ```
 * com.iflytek.adapter.navi
 * com.iflytek.adapter.navi.speech
 * com.leapmotor.speech.tomedia
 * com.iflytek.autofly.sendToSpeech.message
 * com.iflytek.aufofly.sendToSpeech.message   ← 原厂拼写错误，两个都要
 * ```
 *
 * 2. **logcat** —— 广播里常常只有半句或没有原文，真正的识别结果落在日志里
 *    （`SrSolution` / `SpeechState` 那几个 Tag），需要 `adb grant READ_LOGS`。
 *
 * ## 为什么字段要「逐级找」
 *
 * 讯飞给不同场景套了不同外壳：`{"text":"…"}`、`{"semantic":{"slots":[…]}}`、
 * `{"result":{"value":"…"}}`…… 没有一个固定字段。所以按优先级递归挖：
 *
 * ```
 * text → normal_text → name → query → result → value → keyword → semantic → slots
 * ```
 *
 * 这与原版 `Voice.find` 的顺序一致。
 */
object VoiceProtocol {

    // ------------------------------------------------------------------ 广播

    const val A_ASR1 = "com.iflytek.autofly.sendToSpeech.message"
    const val A_ASR2 = "com.iflytek.aufofly.sendToSpeech.message"
    const val A_NAVI = "com.iflytek.adapter.navi"
    const val A_NAVI_SPEECH = "com.iflytek.adapter.navi.speech"
    const val A_MEDIA = "com.leapmotor.speech.tomedia"

    /** 需要注册的全部语音 action。 */
    val ACTIONS: List<String> = listOf(A_ASR1, A_ASR2, A_NAVI, A_NAVI_SPEECH, A_MEDIA)

    /** 广播 extras 里可能装原文的键（原版按这个顺序试）。 */
    val TEXT_KEYS = arrayOf("text", "normal_text", "name", "query", "result", "value", "keyword", "semantic", "slots")

    // ------------------------------------------------------------------ logcat

    /** 四条内置日志正则（原版逐字照抄）。 */
    val LOG_PATTERNS: List<Regex> = listOf(
        Regex("^D/SrSolution\\(\\s*\\d+\\):\\s*ISS_SR_MSG_RESULT:\\s*(\\{.*\\})\\s*$"),
        Regex("^D/SrSolution20051\\(\\s*\\d+\\):.*?\\bs:\\s*(\\{.*\\})\\s*$"),
        Regex("^D/(?:SpeechRecordingState|SpeechContinueState|SpeechBackgroundState|SpeechState)\\(\\s*\\d+\\):\\s*handleSpeechResult results\\s+(\\{.*\\})\\s*$"),
        Regex("\\bSrManager\\b.*?(?:onSrMsgProc:|\\bsb:)\\s*(.*)$"),
    )

    /** 抓日志时要 `-s` 的 TAG（原版只有这几个）。 */
    const val LOG_TAGS =
        "SrSolution:D SrSolution20051:D SpeechRecordingState:D SpeechContinueState:D " +
            "SpeechBackgroundState:D SpeechState:D SrManager:D"

    // ------------------------------------------------------------------ 意图

    enum class Kind {
        /** 导航到某地。 */
        NAV,

        /** 导航回家。 */
        NAV_HOME,

        /** 导航回公司。 */
        NAV_COMPANY,

        /** 退出导航。 */
        EXIT_NAV,

        /** 搜歌播放。 */
        SONG,

        /** 下一首。 */
        NEXT,

        /** 上一首。 */
        PREV,

        /** 暂停。 */
        PAUSE,

        /** 继续播放。 */
        RESUME,

        /** 没听懂 / 不处理。 */
        NONE,
    }

    /** 判定结果。 */
    data class Command(val kind: Kind, val arg: String = "", val raw: String = "")

    /** 下一首的说法。 */
    val NEXT_WORDS = arrayOf("下一首", "下一曲", "下一个", "下首", "切歌", "换一首", "换首", "后面的歌")

    /** 上一首的说法。 */
    val PREV_WORDS = arrayOf("上一首", "上一曲", "上一个", "上首", "前一曲", "前一首", "前面的歌")

    /** 暂停的说法。 */
    val PAUSE_WORDS = arrayOf("先停", "停一下", "暂停", "停止播放", "别放了")

    /** 继续播放的说法。 */
    val RESUME_WORDS = arrayOf("接着放", "接着听", "继续播放", "恢复播放")

    /** 退出导航的说法。 */
    val EXIT_WORDS = arrayOf("退出导航", "结束导航", "取消导航", "关闭导航")

    /** 目的地前面的介词（`导航去人民广场` 里的「去」要剥掉）。 */
    private val DEST_LEAD = Regex("^[去到至往\\s]+")

    /** 句首语气词。 */
    private val HEAD_NOISE = Regex("^[的了\\s]+")

    /** 句尾语气词与标点。 */
    private val TAIL_NOISE = Regex("[吧啊呀哦嗯，。！？、\\s]+$")

    /**
     * 从一段 JSON 里挖出原文。
     *
     * @return 空串 = 这段 JSON 里没有可用的文字
     */
    fun textOf(json: String?): String {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        // 不是 JSON（有些固件直接塞纯文本）⇒ 原样返回。
        if (!raw.startsWith("{") && !raw.startsWith("[")) return raw
        val root = runCatching { JSONObject(raw) }.getOrNull()
        if (root == null) {
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return ""
            return firstText(arr) ?: ""
        }
        return firstText(root) ?: ""
    }

    private fun firstText(node: Any, depth: Int = 0): String? {
        if (depth > 16) return null
        if (node is JSONObject) {
            for (key in TEXT_KEYS) {
                if (!node.has(key)) continue
                val child: Any = node.opt(key) ?: continue
                val found: String? = when (child) {
                    is String -> child.trim().ifEmpty { null }
                    is JSONObject, is JSONArray -> firstText(child, depth + 1)
                    else -> null
                }
                if (!found.isNullOrEmpty()) return found
            }
            // 退一步：任何一个字符串字段（深一层）
            val keys = node.keys()
            while (keys.hasNext()) {
                val value = node.opt(keys.next())
                val found = when (value) {
                    is String -> value.trim().ifEmpty { null }
                    is JSONObject, is JSONArray -> firstText(value, depth + 1)
                    else -> null
                }
                if (!found.isNullOrEmpty()) return found
            }
            return null
        }
        if (node is JSONArray) {
            for (i in 0 until node.length()) {
                val found = firstText(node.opt(i) ?: continue, depth + 1)
                if (!found.isNullOrEmpty()) return found
            }
            return null
        }
        return null
    }

    /** 去掉句首 / 句尾的语气词与标点。 */
    fun clean(text: String): String =
        text.replace(HEAD_NOISE, "").replace(TAIL_NOISE, "").trim()

    /**
     * 判意图。
     *
     * @param text 已清洗的原文
     * @param navGuides 导航引导词（逗号分隔的原文，从 Prefs 来）
     * @param songGuides 点歌引导词
     */
    fun classify(text: String, navGuides: String, songGuides: String): Command {
        val raw = text.trim()
        if (raw.isEmpty()) return Command(Kind.NONE, raw = raw)

        // ① 退出导航（整句命中才算，避免「退出导航模式」被误判）
        if (EXIT_WORDS.any { raw == it }) return Command(Kind.EXIT_NAV, raw = raw)

        // ② 切歌 / 暂停 / 继续：短句整句命中
        if (NEXT_WORDS.any { raw == it || raw.endsWith(it) }) return Command(Kind.NEXT, raw = raw)
        if (PREV_WORDS.any { raw == it || raw.endsWith(it) }) return Command(Kind.PREV, raw = raw)
        if (PAUSE_WORDS.any { raw == it || raw.endsWith(it) }) return Command(Kind.PAUSE, raw = raw)
        if (RESUME_WORDS.any { raw == it || raw.endsWith(it) }) return Command(Kind.RESUME, raw = raw)

        // ③ 回家 / 回公司（原车收藏点）
        if (raw.contains("回家") || raw.contains("导航回家")) return Command(Kind.NAV_HOME, raw = raw)
        if (raw.contains("回公司") || raw.contains("去公司") || raw.contains("导航到公司")) {
            return Command(Kind.NAV_COMPANY, raw = raw)
        }

        // ④ 导航：引导词取**最长**匹配，剩下的当目的地
        val nav = guidesOf(navGuides)
        val navHit = nav.filter { raw.startsWith(it) }.maxByOrNull { it.length }
        if (navHit != null) {
            val dest = raw.removePrefix(navHit).replace(DEST_LEAD, "").trim()
            if (dest.isNotEmpty()) return Command(Kind.NAV, dest, raw)
        }

        // ⑤ 点歌
        val song = guidesOf(songGuides)
        val songHit = song.filter { raw.startsWith(it) }.maxByOrNull { it.length }
        if (songHit != null) {
            val name = raw.removePrefix(songHit).replace(DEST_LEAD, "").trim()
            if (name.isNotEmpty()) {
                // 「播放音乐」这类空指代 ⇒ 只发一次播放键，不去搜
                if (name == "音乐" || name == "歌" || name == "歌曲" || name == "点音乐" || name == "点歌") {
                    return Command(Kind.RESUME, raw = raw)
                }
                return Command(Kind.SONG, name, raw)
            }
            return Command(Kind.RESUME, raw = raw)
        }

        return Command(Kind.NONE, raw = raw)
    }

    /** 逗号分隔的引导词 → 列表。 */
    fun guidesOf(text: String): List<String> =
        text.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.sortedByDescending { it.length }

    /** 意图 → 人读的名字（设置页 / 日志）。 */
    fun kindName(kind: Kind): String = when (kind) {
        Kind.NAV -> "导航"
        Kind.NAV_HOME -> "导航回家"
        Kind.NAV_COMPANY -> "导航回公司"
        Kind.EXIT_NAV -> "退出导航"
        Kind.SONG -> "点歌"
        Kind.NEXT -> "下一首"
        Kind.PREV -> "上一首"
        Kind.PAUSE -> "暂停"
        Kind.RESUME -> "继续播放"
        Kind.NONE -> "未处理"
    }
}
