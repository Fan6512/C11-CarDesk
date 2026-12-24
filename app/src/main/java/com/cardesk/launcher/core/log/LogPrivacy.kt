package com.cardesk.launcher.core.log

/** 日志只记录必要的事件与诊断状态；不保留原文、目的地、坐标或凭据。 */
object LogPrivacy {
    private val sensitive = Regex("(?i)voice|speech|tts|navigation|nav(ui)?|amap|baidu|tencentmap|energycloud|token|password|secret|vin\\b|phone|latitude|longitude|destination|route\\b|语音|导航|播报|目的地|经纬|定位|地址|搜索词|账号|手机号|验证码")
    private val safeFields = setOf("ok", "count", "elapsedMs", "bytes", "status", "enabled", "sdk", "size",
        "durationMs", "width", "height", "retry", "attempt", "remaining", "total", "ageMs")

    fun format(tag: String, message: String, fields: Array<out Pair<String, Any?>>): String {
        if (sensitive.containsMatchIn(tag) || sensitive.containsMatchIn(message) ||
            tag.startsWith("CarDesk/Energy") || tag.startsWith("CarDesk/Keys") ||
            tag.startsWith("CarDesk/Weather")) return "[隐私] 事件正文已省略"
        val safe = fields.filter { (key, value) ->
            key in safeFields && (value is Number || value is Boolean)
        }.toTypedArray()
        return LogFormat.message(message, safe)
    }

    /** 不传出异常原文/原因链；栈帧仍可定位代码位置。 */
    fun safeError(error: Throwable?): Throwable? = error?.let {
        Throwable(it.javaClass.simpleName).apply { stackTrace = it.stackTrace }
    }

    /** 历史日志未经过写入层脱敏，导出只使用固定 tag、级别和时间。 */
    fun recordMetadata(record: LogAnalyzer.Record): String {
        val tag = record.tag.takeIf { it in LogTags.ALL } ?: "CarDesk/Other"
        return "${record.date} ${record.time} ${record.level} $tag : [正文已省略]"
    }

    fun sanitizePreview(text: String): String =
        LogAnalyzer.parseText(text).joinToString("\n") { record ->
            if (sensitive.containsMatchIn(record.tag) || sensitive.containsMatchIn(record.fullText) ||
                record.tag.startsWith("CarDesk/Energy") || record.tag.startsWith("CarDesk/Keys") ||
                record.tag.startsWith("CarDesk/Weather")) recordMetadata(record)
            else record.headerRaw
        }
}
