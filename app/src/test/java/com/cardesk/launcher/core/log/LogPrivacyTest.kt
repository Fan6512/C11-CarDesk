package com.cardesk.launcher.core.log

import org.junit.Assert.*
import org.junit.Test

class LogPrivacyTest {
    @Test fun preservesFixedFailureClassWithoutExceptionText() {
        val msg = LogPrivacy.format("CarDesk/App", "secret", emptyArray(), SecurityException("secret"))
        assertTrue(msg.contains("kind=permission"))
        assertFalse(msg.contains("secret"))
        assertTrue(LogPrivacy.format("CarDesk/App", "[EVT] secret", emptyArray()).contains("kind=action"))
    }
    @Test fun sensitiveMessagesAndFieldsAreNotPersisted() {
        val privateText = "私人内容123"
        assertFalse(LogPrivacy.format("CarDesk/Keys","语音 $privateText", emptyArray()).contains(privateText))
        assertFalse(LogPrivacy.format("CarDesk/NavUI","event $privateText", emptyArray()).contains(privateText))
        assertFalse(LogPrivacy.format("CarDesk/App","event", arrayOf("text" to privateText)).contains(privateText))
        assertTrue(LogPrivacy.format("CarDesk/App","event", arrayOf("count" to 2)).contains("count=2"))
    }
    @Test fun unknownTagAndArbitraryUnlabelledOldValuesAreNeverReturned() {
        val secret = "UnlabelledPrivateValue"
        assertFalse(LogPrivacy.format(secret, secret, emptyArray()).contains(secret))
        val preview = LogPrivacy.sanitizePreview("12-24 08:00:01 I $secret : $secret")
        assertFalse(preview.contains(secret))
        assertTrue(preview.contains("CarDesk/Other"))
        val known = LogPrivacy.sanitizePreview("12-24 08:00:01 I CarDesk/App : $secret")
        assertFalse(known.contains(secret))
    }
    @Test fun developerRecordIncludesBoundedCodeLocationsAndKeepsSensitiveTextOut() {
        val sensitive = "token=cred; VIN123; buyer=12345678901; location=secret; voice=hello; shell=raw"
        val cause = IllegalArgumentException(sensitive).apply {
            stackTrace = arrayOf(StackTraceElement("com.cardesk.launcher.core.LeapTest", "parse", sensitive, 42))
        }
        val error = SecurityException(sensitive, cause).apply {
            stackTrace = arrayOf(StackTraceElement("org.example.Foreign", "ignored", sensitive, 23)) +
                Array(8) { StackTraceElement("com.cardesk.launcher.vehicle.Camera360Link", "evaluate", sensitive, 123 + it) }
        }
        val fields = arrayOf("source" to "LOCAL_LOG", "elapsedMs" to 43, "errorCode" to "DENIED", "shell" to sensitive)
        val detailed = LogPrivacy.format("CarDesk/App", "未捕获异常（进程即将退出）", fields, error, developerDetails = true)
        assertTrue(detailed.contains("event=未捕获异常（进程即将退出）"))
        assertTrue(detailed.contains("exception=java.lang.SecurityException"))
        assertTrue(detailed.contains("cause=java.lang.IllegalArgumentException"))
        assertTrue(detailed.contains("Camera360Link#evaluate:123"))
        assertTrue(detailed.contains("LeapTest#parse:42"))
        assertTrue(detailed.contains("source=LOCAL_LOG"))
        assertTrue(detailed.contains("elapsedMs=43"))
        assertTrue(detailed.contains("errorCode=DENIED"))
        assertEquals(7, " at=".toRegex().findAll(detailed).count())
        assertFalse(detailed.contains("evaluate:129"))
        assertFalse(detailed.contains("Foreign"))
        assertFalse(detailed.contains(sensitive))
        assertFalse(detailed.contains("\n"))

        val preview = LogPrivacy.sanitizePreview("12-24 08:00:01 E CarDesk/App : $detailed")
        assertFalse(preview.contains("SecurityException"))
        assertFalse(preview.contains("Camera360Link"))
        assertFalse(preview.contains("LOCAL_LOG"))
        assertFalse(preview.contains("elapsedMs"))
        val default = LogPrivacy.format("CarDesk/App", "未捕获异常（进程即将退出）", fields, error)
        assertFalse(default.contains("exception="))
        assertFalse(default.contains("source=LOCAL_LOG"))
    }

    @Test fun developerRecordRejectsUnknownFieldsAndFreeText() {
        val input = "not an event: secret=abc"
        val fields = arrayOf("source" to input, "state" to input, "raw" to input, "latitude" to 30.1)
        val record = LogPrivacy.format("CarDesk/App", input, fields, developerDetails = true)
        assertFalse(record.contains("secret"))
        assertFalse(record.contains("latitude"))
        assertFalse(record.contains("30.1"))
        val unknown = LogPrivacy.format(input, "车辆信号自检",
            arrayOf("source" to "LOCAL_LOG"), developerDetails = true)
        assertFalse(unknown.contains("车辆信号自检"))
        assertFalse(unknown.contains("LOCAL_LOG"))
    }

    @Test fun legacyRecordExportDropsBodyAndContinuation() {
        val record = LogAnalyzer.Record("12-24","08:00:01",'I',"CarDesk/Keys","秘密","原文",listOf("堆栈秘密"))
        val exported = LogPrivacy.recordMetadata(record)
        assertFalse(exported.contains("秘密"))
        assertFalse(exported.contains("原文"))
    }
}
