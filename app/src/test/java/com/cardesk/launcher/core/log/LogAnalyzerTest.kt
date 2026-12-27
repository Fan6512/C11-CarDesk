package com.cardesk.launcher.core.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogAnalyzerTest {

    @Test
    fun blindCandidateUsesExistingHealthReportWithoutClaimingSourceReady() {
        val ring = com.cardesk.launcher.blind.BlindSourcePlan.FirmwareObservation.RING_CANDIDATE
        val unknown = com.cardesk.launcher.blind.BlindSourcePlan.FirmwareObservation.UNKNOWN
        val auto = com.cardesk.launcher.blind.BlindPreviewSettings.Source.AUTO
        val section = DiagnosticProbe.blindSection(ring, auto)
        val report = LogAnalyzer.analyze(emptyList(), nowMs = 0L,
            runtimeSections = listOf("C11 补盲" to section)).toText()
        assertTrue(report.contains("[C11 补盲]"))
        assertTrue(report.contains("固件自动匹配：环影读取候选（车型待核实）"))
        assertTrue(report.contains("视频来源预览偏好：自动识别"))
        assertTrue(report.contains("真实取流：未接通"))
        assertTrue(report.contains("原厂共享授权：待核实"))
        assertTrue(report.contains("原厂资源归属：待核实"))
        val missing = DiagnosticProbe.blindSection(unknown, null)
        assertTrue(missing.contains("固件自动匹配：待核实"))
        assertTrue(missing.contains("视频来源预览偏好：待核实"))
        assertTrue(missing.contains("真实取流：未接通"))
    }

    @Test
    fun parseHeaderAndStackContinuation() {
        val lines = listOf(
            "12-24 08:00:01.123 I CarDesk/App : 启动完成 version=1",
            "12-24 08:00:02.456 E CarDesk/Vehicle : 写入失败 SecurityException: Permission denial",
            "java.lang.SecurityException: write denied",
            "\tat android.os.Parcel.readException(Parcel.java:1)",
            "Caused by: java.lang.IllegalStateException: denied",
            "",
        )
        val records = LogAnalyzer.parseLines(lines)
        assertEquals(2, records.size)
        assertEquals('I', records[0].level)
        assertEquals("08:00:01", records[0].time)
        assertEquals(3, records[1].continuation.size)
        assertTrue(records[1].fullText.contains("at android.os.Parcel"))
        // 续行里的 "IllegalStateException" 也在 fullText 中参与匹配
        assertTrue(records[1].fullText.contains("Caused by"))
    }

    @Test
    fun filterModesBehaveAsExpected() {
        val lines = listOf(
            "12-24 09:00:00.000 D CarDesk/Scene : debug detail",
            "12-24 09:00:01.000 I CarDesk/Scene : 普通信息",
            "12-24 09:00:02.000 W CarDesk/Signal : 胎压暂时未读到",
            "12-24 09:00:03.000 E CarDesk/App : 普通错误日志",
            "12-24 09:00:04.000 W CarDesk/Vehicle : java.lang.SecurityException: Permission denial",
            "12-24 09:00:05.000 I CarDesk/Signal : 本地动力类型判型完成",
        )
        val records = LogAnalyzer.parseLines(lines)
        assertEquals(6, LogAnalyzer.filter(records, LogAnalyzer.FilterMode.ALL).size)
        assertEquals(1, LogAnalyzer.filter(records, LogAnalyzer.FilterMode.ERROR).size)
        assertEquals(3, LogAnalyzer.filter(records, LogAnalyzer.FilterMode.WARN_UP).size)

        val issues = LogAnalyzer.filter(records, LogAnalyzer.FilterMode.ISSUES)
        // 普通错误 E + SecurityException 警告 W（普通胎压 W 不算异常规则）
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.message.contains("普通错误") || it.message.contains("SecurityException") })

        val signal = LogAnalyzer.filter(records, LogAnalyzer.FilterMode.SIGNAL)
        assertTrue(signal.any { it.message.contains("判型") })
        assertTrue(signal.any { it.tag == "CarDesk/Signal" })

        val queried = LogAnalyzer.filter(records, LogAnalyzer.FilterMode.ALL, query = "胎压")
        assertEquals(1, queried.size)
    }

    @Test
    fun scanIssuesAggregatesAndLeavesGenericErrorsFallback() {
        val lines = buildList {
            repeat(3) { i ->
                add(String.format("12-24 10:00:0%d.000 W CarDesk/Vehicle : SecurityException: Permission denial", i))
            }
            repeat(4) { i ->
                add(String.format("12-24 10:01:0%d.000 E CarDesk/Dock : 莫名其妙的崩溃性错误 %d", i, i))
            }
            add("12-24 10:02:00.000 W CarDesk/App : 底座离线，跳过本次请求")
        }
        val report = LogAnalyzer.analyze(LogAnalyzer.parseLines(lines), nowMs = 1000L)
        val security = report.hits.first { it.rule.id == "security" }
        assertEquals(3, security.count)
        assertEquals("10:00:00", security.firstTime)
        assertEquals("10:00:02", security.lastTime)
        assertEquals(2, security.samples.size)

        val generic = report.hits.first { it.rule.id == "other_error" }
        assertEquals(4, generic.count)
        assertTrue("已归入 security 规则的 E/W 不应重复计入 other_error", generic.samples.none { it.textContainsSecurity() })

        val offline = report.hits.first { it.rule.id == "privilege_offline" }
        assertEquals(1, offline.count)

        assertEquals(4, report.errorCount)
        assertEquals(4, report.warnCount)
        // security 是 HIGH -> verdictLevel = 3
        assertEquals(3, report.verdictLevel)
        val text = report.toText()
        assertTrue(text.contains("系统权限拒绝"))
        assertTrue(text.contains("建议"))
        assertTrue(text.contains("health_report.txt"))
    }

    private fun String.textContainsSecurity(): Boolean = contains("SecurityException")

    @Test
    fun healthyLogsProduceOkVerdictAndRuntimeSections() {
        val lines = listOf(
            "12-24 11:00:00.000 I CarDesk/App : 启动完成",
            "12-24 11:00:01.000 D CarDesk/Scene : 刷新界面",
        )
        val report = LogAnalyzer.analyze(
            LogAnalyzer.parseLines(lines),
            nowMs = 0L,
            runtimeSections = listOf("动力类型" to "当前：纯电（手动选择）"),
        )
        assertEquals(0, report.verdictLevel)
        assertTrue(report.hits.isEmpty())
        val text = report.toText()
        assertTrue(text.contains("未见明显异常"))
        assertTrue(text.contains("[动力类型]"))
        assertTrue(text.contains("当前：纯电（手动选择）"))
    }

    @Test
    fun garbageInputNeverThrows() {
        val records = LogAnalyzer.parseLines(listOf("abc", "   ", "12-24  99:99:99.000 X broken", "trace tail"))
        assertTrue(records.isNotEmpty())
        val report = LogAnalyzer.analyze(records)
        assertTrue(report.toText().isNotBlank())
    }
}
