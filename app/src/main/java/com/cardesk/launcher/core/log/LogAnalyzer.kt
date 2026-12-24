package com.cardesk.launcher.core.log

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志检测工具核心（**纯 JVM、零 Android import**，可在本地与 GitHub Actions 直接跑单测）。
 *
 * 职责：
 * 1. 解析 `MM-dd HH:mm:ss(.SSS) L/LEVEL tag : message` 落盘格式（兼容 `D/I/E/W` 与
 *    `DEBUG/INFO/WARN/ERROR` 全称；不支持 `adb logcat` 的 `PID TID` threadtime 格式），
 *    并把紧跟其后的堆栈行（`at ...` / `Caused by ...` / 无前导时间戳行）归入上一条记录；
 * 2. 提供车主友好的筛选模式（全部 / 仅错误 / 警告+ / 异常扫描 / 车控信号）；
 * 3. 按**异常规则库**聚合命中（崩溃、ANR、SecurityException 权限拒绝、ADB 断开、底座离线、
 *    车控写入失败、信号缺失、云端 token 失效、日志落盘降级、动力类型未判定），
 *    并给每一类附上「车主接下来该怎么做」的建议。
 */
object LogAnalyzer {

    enum class Severity(val label: String, val rank: Int) {
        LOW("低", 1),
        MEDIUM("中", 2),
        HIGH("高", 3),
    }

    enum class FilterMode(val label: String) {
        ALL("全部"),
        ERROR("仅错误"),
        WARN_UP("警告+"),
        ISSUES("异常"),
        SIGNAL("车控信号"),
    }

    /** 一条结构化日志记录（含其后续多行堆栈/续行）。 */
    data class Record(
        val date: String,
        /** `HH:mm:ss`（不含毫秒，方便窄栏展示）。 */
        val time: String,
        val level: Char,
        val tag: String,
        val message: String,
        val headerRaw: String,
        val continuation: List<String> = emptyList(),
    ) {
        val fullText: String
            get() = if (continuation.isEmpty()) message else (listOf(message) + continuation).joinToString("\n")

        val rawText: String
            get() = if (continuation.isEmpty()) headerRaw else (listOf(headerRaw) + continuation).joinToString("\n")

        /** 时间 + 短 tag + 消息，用于报告里的样例行。 */
        fun shortLine(maxLen: Int = 180): String {
            val body = if (continuation.isEmpty()) message else message + " [续行×" + continuation.size + "]"
            val s = if (time.isEmpty()) body else "$time $tag $body"
            return if (s.length <= maxLen) s else s.take(maxLen - 1) + "…"
        }
    }

    data class IssueRule(
        val id: String,
        val title: String,
        val severity: Severity,
        val pattern: Regex,
        val advice: String,
    )

    data class IssueHit(
        val rule: IssueRule,
        val count: Int,
        val firstTime: String,
        val lastTime: String,
        val samples: List<String>,
    )

    data class HealthReport(
        val generatedAtMs: Long,
        val scannedRecords: Int,
        val errorCount: Int,
        val warnCount: Int,
        val hits: List<IssueHit>,
        val runtimeSections: List<Pair<String, String>> = emptyList(),
    ) {
        /** 结论等级：0 正常，1 有警告，2 有异常，3 有严重异常。 */
        val verdictLevel: Int
            get() = when {
                hits.any { it.rule.severity == Severity.HIGH } || errorCount >= 10 -> 3
                errorCount > 0 || hits.isNotEmpty() -> 2
                warnCount > 0 -> 1
                else -> 0
            }

        val verdictLabel: String
            get() = when (verdictLevel) {
                3 -> "发现严重异常，建议导出诊断包发给开发"
                2 -> "发现异常，建议查看下方明细"
                1 -> "有警告但未见错误，功能大体可用"
                else -> "未见明显异常"
            }

        fun shortSummary(): String = buildString {
            append(verdictLabel).append('\n')
            append("错误 ").append(errorCount).append(" · 警告 ").append(warnCount)
                .append(" · 命中规则 ").append(hits.size).append(" 类")
        }

        fun toText(): String {
            val sb = StringBuilder()
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(generatedAtMs))
            sb.append("CarDesk 日志健康自检报告\n")
            sb.append("生成时间：").append(stamp).append('\n')
            sb.append("自检结论：").append(verdictLabel).append('\n')
            sb.append("扫描范围：").append(scannedRecords).append(" 条记录（错误 ")
                .append(errorCount).append("，警告 ").append(warnCount).append("）\n")

            sb.append("\n---- 异常扫描（命中 ").append(hits.size).append(" 类）----\n")
            if (hits.isEmpty()) {
                sb.append("未命中预置异常规则。如仍有体感问题，可在「全部」或「车控信号」筛选下核对最近日志。\n")
            } else {
                for ((idx, h) in hits.withIndex()) {
                    sb.append(idx + 1).append(". [").append(h.rule.severity.label).append("] ")
                        .append(h.rule.title).append(" ×").append(h.count)
                        .append("（首次 ").append(h.firstTime).append("，最近 ").append(h.lastTime).append("）\n")
                    sb.append("   建议：").append(h.rule.advice).append('\n')
                    h.samples.forEachIndexed { i, line ->
                        sb.append("   样例").append(i + 1).append("：").append(line).append('\n')
                    }
                }
            }

            if (runtimeSections.isNotEmpty()) {
                sb.append("\n==== 运行状态快照 ====\n")
                for ((title, body) in runtimeSections) {
                    sb.append("\n[").append(title).append("]\n").append(body.trim()).append('\n')
                }
            }
            sb.append("\n提示：本报告会随「导出诊断包」写入 zip 内的 health_report.txt，\n")
                .append("同时包内 filtered_issues.log 仅记录命中的时间、级别和类型，不含原文与堆栈。\n")
            return sb.toString()
        }
    }

    /** 兼容标准落盘行与 Android logcat 常见格式。 */
    private val HEADER_REGEX = Regex(
        "^(\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}:\\d{2})(?:\\.\\d{3})?\\s+([DIEW]|DEBUG|INFO|WARN|ERROR)\\s+(\\S+)\\s*:\\s?(.*)$",
    )

    fun parseLines(lines: List<String>): List<Record> {
        val out = ArrayList<Record>()
        for (raw in lines) {
            val line = raw.trimEnd('\r', '\n')
            if (line.isBlank()) continue
            val m = HEADER_REGEX.find(line)
            if (m != null) {
                val (date, time, lvl, tag, msg) = m.destructured
                out.add(Record(date, time, lvl[0], tag, msg, line))
            } else {
                val last = out.lastOrNull()
                if (last != null) {
                    out[out.lastIndex] = last.copy(continuation = last.continuation + line)
                } else {
                    out.add(Record("", "", 'I', "", line, line))
                }
            }
        }
        return out
    }

    fun parseText(text: String): List<Record> = parseLines(text.split('\n'))

    val OTHER_ERROR_RULE = IssueRule(
        id = "other_error",
        title = "其他错误日志（未归入上方预置类别）",
        severity = Severity.MEDIUM,
        pattern = Regex(".*"),
        advice = "看下方样例的时间点与 tag；导出诊断包后把 zip 发给开发做精确对照。",
    )

    val RULES: List<IssueRule> = listOf(
        IssueRule(
            id = "crash",
            title = "崩溃 / 未捕获异常",
            severity = Severity.HIGH,
            pattern = Regex("FATAL EXCEPTION|AndroidRuntime.*(Exception|Error)|Process: com\\.cardesk\\.launcher.*PID|java\\.lang\\.(NullPointerException|OutOfMemoryError|RuntimeException)"),
            advice = "记录异常发生时间，立即「导出并分享」诊断包发给开发；期间避免连续点击同一操作。",
        ),
        IssueRule(
            id = "anr",
            title = "ANR 应用无响应 / 主线程卡顿超时",
            severity = Severity.HIGH,
            pattern = Regex("\\bANR in\\b|Input dispatching timed out"),
            advice = "可能是车机 CPU 满载或桌面主线程被阻塞；重启车机后若仍复现，请导出诊断包。",
        ),
        IssueRule(
            id = "security",
            title = "系统权限拒绝（SecurityException / Permission denial）",
            severity = Severity.HIGH,
            pattern = Regex("SecurityException|Permission denial|Permission\\s+[\\w.]+\\s+denial|Neither user \\d+ nor current process has"),
            advice = "车机系统级权限未放行：权限未确认时保持只读；需要功能可在设置中主动检查权限。",
        ),
        IssueRule(
            id = "perm",
            title = "必需权限缺失 / 自动授权未完成",
            severity = Severity.MEDIUM,
            pattern = Regex("启动权限自查发现缺失|权限自查[^\\n]*未授予|自动授权失败|pm grant[^\\n]*Failure"),
            advice = "打开设置 → 权限自查；仅按需要由用户主动授权。",
        ),
        IssueRule(
            id = "adb",
            title = "ADB / shell 通道未连接",
            severity = Severity.MEDIUM,
            pattern = Regex("5555 端口未监听|静默 ADB 未连接|未授权（需一次性点|shell 无响应|adbd[^\\n]*offline|Connection refused[^\\n]*5555"),
            advice = "调试连接未启用时保持普通桌面功能；如确有需要请从设置中主动管理权限。",
        ),
        IssueRule(
            id = "privilege_offline",
            title = "C11Privilege 权限底座离线",
            severity = Severity.MEDIUM,
            pattern = Regex("底座离线|PrivilegeBridge[^\\n]*失败|127\\.0\\.0\\.1:8092[^\\n]*(失败|超时|拒绝|无响应)"),
            advice = "确认 C11Privilege 底座已安装并被系统允许自启；底座不在线时高级信号读取与静默授权能力会降级。",
        ),
        IssueRule(
            id = "vehicle_write",
            title = "车控指令写入失败",
            severity = Severity.MEDIUM,
            pattern = Regex("车控[^\\n]*写入失败|lastWriteOk=false|能量模式下发[^\\n]*ok=false|强制保电[^\\n]*失败|SpeechCtl[^\\n]*delivered=false"),
            advice = "多数是车控授权未完成：到设置 → 车辆信息做「车控与车辆数据」授权；在动力类型未确认时能量模式/保电也会被主动门控。",
        ),
        IssueRule(
            id = "signal",
            title = "车辆本地信号读取异常 / 日志通道受阻",
            severity = Severity.MEDIUM,
            pattern = Regex("LogFileChannel[^\\n]*(失败|权限|不可读)|READ_LOGS[^\\n]*(denied|拒绝|缺失)|leap_logcat[^\\n]*(无法|失败|not found)"),
            advice = "本地续航/SOC 优先读车机日志：请在权限面板确认「读取系统日志（READ_LOGS）」已授予。",
        ),
        IssueRule(
            id = "storage",
            title = "日志落盘降级 / 车机存储不足",
            severity = Severity.MEDIUM,
            pattern = Regex("日志落盘已降级|磁盘剩余空间不足|No space left on device"),
            advice = "车机可用存储不足导致日志只写 Logcat；清理部分不用的应用或视频后重启桌面。",
        ),
        IssueRule(
            id = "cloud",
            title = "云端登录态失效 / 云端接口异常",
            severity = Severity.LOW,
            pattern = Regex("refreshToken[^\\n]*(失败|失效|401)|登录已过期|云端请求失败|Unauthorized"),
            advice = "云端仅作辅助信号。到设置 → 零跑账号重新登录即可恢复；不登录也不影响本地信号与桌面功能。",
        ),
        IssueRule(
            id = "powertrain_unknown",
            title = "动力类型未判定 / 判型证据不足",
            severity = Severity.LOW,
            pattern = Regex("本地动力类型采集异常|动力类型[^\\n]*(仍未判出|未判定)"),
            advice = "若您是纯电版且看到判型提示，直接选「我是纯电版」或在设置 → 车控 → 动力类型手动指定一次即可永久生效。",
        ),
    )

    internal fun matchesRule(rule: IssueRule, text: String): Boolean =
        rule.pattern.containsMatchIn(text) || text.split(' ', '\n').contains("issue=${rule.id}")

    /** 执行规则聚合扫描（同一条记录命中多条不同规则时分别计入对应规则）。 */
    fun scanIssues(records: List<Record>, sampleLimit: Int = 2): List<IssueHit> {
        val hits = ArrayList<IssueHit>()
        val matchedSpecific = BooleanArray(records.size)
        for (rule in RULES) {
            val times = ArrayList<String>()
            val samples = ArrayList<String>()
            var count = 0
            for ((idx, r) in records.withIndex()) {
                if (matchesRule(rule, r.fullText)) {
                    count++
                    matchedSpecific[idx] = true
                    if (r.time.isNotEmpty()) times.add(r.time)
                    if (samples.size < sampleLimit) samples.add(r.shortLine())
                }
            }
            if (count > 0) {
                val first = times.firstOrNull() ?: "-"
                val last = times.lastOrNull() ?: first
                hits.add(IssueHit(rule, count, first, last, samples))
            }
        }
        val otherCount = records.indices.count { records[it].level == 'E' && !matchedSpecific[it] }
        if (otherCount > 0) {
            val unmatched = records.filterIndexed { idx, r -> r.level == 'E' && !matchedSpecific[idx] }
            val times = unmatched.map { it.time }.filter { it.isNotEmpty() }
            val first = times.firstOrNull() ?: "-"
            val last = times.lastOrNull() ?: first
            hits.add(IssueHit(OTHER_ERROR_RULE, otherCount, first, last, unmatched.take(sampleLimit).map { it.shortLine() }))
        }
        return hits.sortedWith(compareByDescending<IssueHit> { it.rule.severity.rank }.thenByDescending { it.count })
    }

    fun analyze(
        records: List<Record>,
        nowMs: Long = System.currentTimeMillis(),
        runtimeSections: List<Pair<String, String>> = emptyList(),
    ): HealthReport = HealthReport(
        generatedAtMs = nowMs,
        scannedRecords = records.size,
        errorCount = records.count { it.level == 'E' },
        warnCount = records.count { it.level == 'W' },
        hits = scanIssues(records),
        runtimeSections = runtimeSections,
    )

    /** 按筛选模式过滤；返回**最新在前还是原始时间正序？统一保持时间正序并截断保留最新 [maxOut] 条**。 */
    fun filter(
        records: List<Record>,
        mode: FilterMode,
        query: String? = null,
        maxOut: Int = 200,
    ): List<Record> {
        val q = query?.trim()?.takeIf { it.isNotEmpty() }
        val predicate: (Record) -> Boolean = when (mode) {
            FilterMode.ALL -> { _ -> true }
            FilterMode.ERROR -> { r -> r.level == 'E' }
            FilterMode.WARN_UP -> { r -> r.level == 'W' || r.level == 'E' }
            FilterMode.ISSUES -> { r -> r.level == 'E' || RULES.any { rule -> matchesRule(rule, r.fullText) } }
            FilterMode.SIGNAL -> { r ->
                r.tag in SIGNAL_TAGS || SIGNAL_KEYWORDS.any { k -> r.fullText.contains(k) }
            }
        }
        val matched = records.asSequence()
            .filter(predicate)
            .filter { r -> q == null || r.fullText.contains(q, ignoreCase = true) }
            .toList()
        return matched.takeLast(maxOut)
    }

    private val SIGNAL_TAGS = setOf(
        "CarDesk/Vehicle", "CarDesk/Signal", "CarDesk/Setting", "CarDesk/App", "CarDesk/Sys",
    )
    private val SIGNAL_KEYWORDS = listOf("动力类型", "VehicleSignalHub", "PrivilegeBridge", "底座", "判型")
}
