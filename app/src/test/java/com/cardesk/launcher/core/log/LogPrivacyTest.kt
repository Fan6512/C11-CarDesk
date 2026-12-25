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
    @Test fun legacyRecordExportDropsBodyAndContinuation() {
        val record = LogAnalyzer.Record("12-24","08:00:01",'I',"CarDesk/Keys","秘密","原文",listOf("堆栈秘密"))
        val exported = LogPrivacy.recordMetadata(record)
        assertFalse(exported.contains("秘密"))
        assertFalse(exported.contains("原文"))
    }
}
