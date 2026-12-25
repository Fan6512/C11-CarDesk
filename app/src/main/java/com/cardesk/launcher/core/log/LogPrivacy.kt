package com.cardesk.launcher.core.log

/** 原始日志正文和未知 tag 都不通过日志边界，只输出固定事件分类及明确的数字/布尔元数据。 */
object LogPrivacy {
    private val safeFields = setOf("ok", "count", "elapsedMs", "bytes", "status", "enabled", "sdk", "size",
        "durationMs", "width", "height", "retry", "attempt", "remaining", "total", "ageMs")

    fun safeTag(tag: String): String = if (tag in LogTags.ALL) tag else "CarDesk/Other"

    private fun issueMarkers(text: String): String =
        LogAnalyzer.RULES.filter { rule ->
            LogAnalyzer.matchesRule(rule, text)
        }.joinToString(" ") { "issue=${it.id}" }

    fun format(tag: String, message: String, fields: Array<out Pair<String, Any?>>,
               error: Throwable? = null): String {
        // 原始内容只在内存中用于识别已有固定异常类别，不输出任何自由文本或异常原文。
        val issues = issueMarkers(message + " " + (error?.javaClass?.name ?: ""))
        val safe = if (tag in LogTags.ALL) fields.filter { (key, value) ->
            key in safeFields && (value is Int || value is Long || value is Float || value is Double ||
                value is Byte || value is Short || value is Boolean)
        }.toTypedArray() else emptyArray()
        val category = when (error) {
            is SecurityException -> "permission"
            is java.io.IOException -> "io"
            is IllegalArgumentException -> "argument"
            null -> if (message.startsWith("[EVT]")) "action" else "event"
            else -> "exception"
        }
        val site = error?.stackTrace?.firstOrNull { it.className.startsWith("com.cardesk.launcher.") }
        val location = site?.let { " site=" + (it.className + "#" + it.methodName + "#" + it.lineNumber).hashCode() }.orEmpty()
        return LogFormat.message(
            ("[事件] kind=$category$location $issues").trimEnd(),
            safe,
        )
    }

    fun recordMetadata(record: LogAnalyzer.Record): String {
        val issues = issueMarkers(record.fullText)
        return "${record.date} ${record.time} ${record.level} ${safeTag(record.tag)} : [事件]" +
            if (issues.isEmpty()) "" else " $issues"
    }

    fun sanitizePreview(text: String): String =
        LogAnalyzer.parseText(text).joinToString("\n") { recordMetadata(it) }
}
