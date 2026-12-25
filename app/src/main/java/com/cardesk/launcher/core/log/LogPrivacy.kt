package com.cardesk.launcher.core.log

/**
 * 调试级本机日志保留经审核的事件描述与代码位置；不把任意 String、异常原文
 * 或外部回包写进 Logcat / 私有文件。分享诊断包始终走独立的精简格式。
 */
object LogPrivacy {
    private val safeFields = setOf("ok", "count", "elapsedMs", "bytes", "status", "enabled", "sdk", "size",
        "durationMs", "width", "height", "retry", "attempt", "remaining", "total", "ageMs")
    private val developerFields = setOf("completed", "secure", "logs", "current", "on", "view", "keyCode",
        "action", "driveMode", "delayMs", "hits", "bootMs", "fromValue", "toValue", "errorCode",
        "score", "opened", "verified", "released", "timeoutMs", "priority", "stale")

    // Exact literals, not a general free-text fallback. Strings placed in these fields
    // must be fixed vocabulary; no user, account, address, URL, command or payload values.
    private val developerEnumFields = mapOf(
        "source" to setOf("PRIVILEGE_LIVE", "PRIVILEGE_SETTINGS", "LOCAL_LOG", "SETTINGS_GLOBAL", "UDS_BMS", "CLOUD",
            "底座实时", "底座设置", "本地日志", "系统设置", "BMS诊断", "云端辅助",
            "none", "local_auto", "cloud_auto", "manual"),
        "phase" to setOf("START", "READ", "VALIDATE", "APPLY", "VERIFY", "STOP"),
        "channel" to setOf("leapmotor", "adaptapi", "aosp", "mock", "直连 ADB", "静默 ADB", "底座", "shell"),
        "gesture" to setOf("NONE", "SINGLE", "DOUBLE", "LONG"),
        "state" to setOf("READY", "OFFLINE", "BLOCKED", "UNKNOWN", "CONFIRMED", "PENDING"),
        "type" to setOf("BEV", "REEV", "UNKNOWN"),
        "errorCode" to setOf("DENIED", "TIMEOUT", "DISCONNECTED", "NOT_SUPPORTED", "UNCONFIRMED"),
    )

    private val developerMessages = setOf(
        "未捕获异常（进程即将退出）", "启动权限自查失败，不推断授权成功", "启动权限自查：全部权限已具备",
        "启动权限自查发现缺失", "启动权限自查：仅可选权限未授予，不弹窗", "开始静默批量授权",
        "打开设置页失败", "借 shell 自授权", "写设置已获权限，改回直连", "读日志已获权限，改回直读",
        "日志可读性验证", "一次性授权：执行结果", "一次性授权：部分权限待确认", "静默 ADB 授权失败", "静默 ADB 授权异常", "静默 ADB 已连接",
        "车控自检开始", "车控自检：写入失败", "重连车控通道", "断开旧通道异常", "切换车控通道实现",
        "Settings.Global 直写被拒（返回 false），改走 ADB", "Settings.Global 直写异常，改走 ADB",
        "写车控设置失败：权限/底座都不可用", "写设置(底座 shell)", "360 状态通知",
        "360 操作被忽略（车控未初始化）", "360 视角切换被忽略（车控未初始化）", "调度 360 视角",
        "回读全量失败", "回读分区属性失败", "空调状态变化", "车辆信号自检", "PowertrainService 已加载",
        "按键增强：收到方控广播", "按键增强：执行动作", "按键增强：切换 360", "方控接管：双击成立",
        "快捷键动作未执行：安全限制或绑定不完整", "生成诊断包自检附件失败", "VehicleSignalHub 采集异常",
    )
    private val classPattern = Regex("[A-Za-z_][A-Za-z0-9_.$]{0,159}")
    private val methodPattern = Regex("(?:[A-Za-z_][A-Za-z0-9_$]{0,95}|<init>|<clinit>)")
    private const val MAX_FIELDS = 20
    private const val MAX_FRAMES_PER_CAUSE = 6
    private const val MAX_CAUSES = 2

    fun safeTag(tag: String): String = if (tag in LogTags.ALL) tag else "CarDesk/Other"

    private fun issueMarkers(text: String): String =
        LogAnalyzer.RULES.filter { rule ->
            LogAnalyzer.matchesRule(rule, text)
        }.joinToString(" ") { "issue=${it.id}" }

    fun format(tag: String, message: String, fields: Array<out Pair<String, Any?>>,
               error: Throwable? = null, developerDetails: Boolean = false): String {
        val knownTag = tag in LogTags.ALL
        val developer = knownTag && developerDetails
        val issues = issueMarkers(message.take(2048) + " " + (error?.javaClass?.name ?: ""))
        val safe = if (knownTag) fields.asSequence().filter { (key, value) ->
            val safeScalar = value is Int || value is Long || value is Float || value is Double ||
                value is Byte || value is Short || value is Boolean
            (safeScalar && (key in safeFields || developer && key in developerFields)) ||
                (developer && value is String && developerEnumFields[key]?.contains(value) == true)
        }.take(MAX_FIELDS).toList().toTypedArray() else emptyArray()
        val category = when (error) {
            is SecurityException -> "permission"
            is java.io.IOException -> "io"
            is IllegalArgumentException -> "argument"
            null -> if (message.startsWith("[EVT]")) "action" else "event"
            else -> "exception"
        }
        val description = message.removePrefix("[EVT] ")
        val details = buildString {
            append("[事件] kind=").append(category)
            if (developer && description in developerMessages) append(" event=").append(description)
            if (issues.isNotEmpty()) append(' ').append(issues)
        }
        val record = LogFormat.message(details, safe)
        return if (developer && error != null) "$record${safeTrace(error)}" else record
    }

    private fun safeTrace(error: Throwable): String = buildString {
        var current: Throwable? = error
        repeat(MAX_CAUSES) {
            val cause = current ?: return@repeat
            val name = cause.javaClass.name
            if (classPattern.matches(name)) append(if (it == 0) " exception=" else " cause=").append(name)
            val locations = cause.stackTrace.asSequence()
                .filter { frame ->
                    frame.className.startsWith("com.cardesk.launcher.") &&
                        classPattern.matches(frame.className) && methodPattern.matches(frame.methodName)
                }.take(MAX_FRAMES_PER_CAUSE)
            locations.forEach { frame ->
                append(" at=").append(frame.className).append('#').append(frame.methodName)
                    .append(':').append(frame.lineNumber)
            }
            current = cause.cause.takeUnless { it === cause }
        }
    }

    fun recordMetadata(record: LogAnalyzer.Record): String {
        val issues = issueMarkers(record.fullText)
        return "${record.date} ${record.time} ${record.level} ${safeTag(record.tag)} : [事件]" +
            if (issues.isEmpty()) "" else " $issues"
    }

    fun sanitizePreview(text: String): String =
        LogAnalyzer.parseText(text).joinToString("\n") { recordMetadata(it) }
}
