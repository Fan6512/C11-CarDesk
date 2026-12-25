package com.cardesk.launcher.core

import android.content.ComponentName
import android.content.Intent
import com.cardesk.launcher.core.voice.VoiceProtocol
import com.cardesk.launcher.core.voice.VoiceRuntime
import com.cardesk.launcher.core.wheel.WheelProtocol
import com.cardesk.launcher.core.wheel.WheelRuntime
import com.cardesk.launcher.ui.KeyActionExecutor
import com.cardesk.launcher.ui.OemKeyReceiver
import com.cardesk.launcher.ui.VoiceReceiver
import com.cardesk.launcher.ui.WheelReceiver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BroadcastBoundaryTest {
    @Test fun bypassMatchesStockMediaBeforeGestureHandling() {
        val delivery = com.cardesk.launcher.core.wheel.WheelDeliver
        val bypass = setOf("com.leapmotor.multimedia")
        assertTrue(delivery.bypassed(bypass, "com.leapmotor.multimedia"))
        assertTrue(delivery.bypassed(bypass, "com.leapmotor.multimedia.radio"))
        assertFalse(delivery.bypassed(bypass, "com.leapmotor.multimedia2"))
    }

    @Test fun delayedVoiceActionsStayInsideChosenPackage() {
        val guard = com.cardesk.launcher.core.a11y.LeapA11y
        assertTrue(guard.matchesTarget("music", "music", "music"))
        assertFalse(guard.matchesTarget("music", "vehicle", "music"))
        assertFalse(guard.matchesTarget("music", "music", "music.other"))
        assertFalse(guard.matchesTarget("music", null, "music"))
    }

    @Test fun oemReceiversStayExportedAndProtocolsRemainDistinct() {
        val app = RuntimeEnvironment.getApplication()
        for (receiver in listOf(OemKeyReceiver::class.java, WheelReceiver::class.java, VoiceReceiver::class.java)) {
            assertTrue(app.packageManager.getReceiverInfo(ComponentName(app, receiver), 0).exported)
        }
        assertEquals(3, WheelProtocol.ACTIONS.size)
        assertEquals(5, VoiceProtocol.ACTIONS.size)
        assertFalse(WheelProtocol.isWheelAction(VoiceProtocol.A_MEDIA))
        assertEquals(WheelProtocol.Act.NEXT, WheelProtocol.actOf(WheelProtocol.V_NEXT))
        assertEquals(VoiceProtocol.Kind.NEXT, VoiceProtocol.classify("下一首", "", "").kind)
        assertEquals(VoiceProtocol.Kind.NAV, VoiceProtocol.classify("导航去车站", "导航去", "").kind)
        assertEquals(VoiceProtocol.Kind.SONG, VoiceProtocol.classify("播放测试歌曲", "", "播放").kind)
    }

    @Test fun voiceOptInDeduplicatesAndRespectsNavigationSwitch() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = Prefs(app)
        prefs.leapVoiceOn = false
        prefs.leapVoiceLog = false
        prefs.leapVoiceNav = false
        VoiceRuntime.reset()
        val input = Intent(VoiceProtocol.A_NAVI).putExtra("text", "退出导航")
        VoiceReceiver().onReceive(app, input)
        assertEquals(0, VoiceRuntime.rxCount)
        prefs.leapVoiceOn = true
        VoiceRuntime.install(app)
        assertTrue(VoiceRuntime.isRegistered())
        VoiceReceiver().onReceive(app, Intent("other").putExtra("text", "退出导航"))
        assertEquals(0, VoiceRuntime.rxCount)
        VoiceReceiver().onReceive(app, input)
        VoiceRuntime.onIntent(app, input)
        assertEquals(1, VoiceRuntime.rxCount)
        assertTrue(VoiceRuntime.lastResult.contains("导航开关未开"))
        assertEquals(VoiceProtocol.Kind.NONE, VoiceProtocol.classify("不要退出导航", "", "").kind)
    }

    @Test fun unclaimedWheelFramesAndBlockedGesturePassThrough() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = Prefs(app)
        prefs.leapWheelOn = false
        val frame = Intent(WheelProtocol.ACT_CTRL).putExtra("value", 9988)
        assertFalse(WheelRuntime.onIntent(app, frame))
        prefs.leapWheelOn = true
        assertFalse(WheelRuntime.onIntent(app, frame))
        assertFalse(WheelRuntime.onIntent(app, frame))
        prefs.keysEnhanced = true
        prefs.voiceLongAction = Prefs.ACTION_DRIVE_MODE
        val executor = KeyActionExecutor(app, prefs, { fail("unexpected camera toggle") })
        val key = OemKeyProtocol.OemKeyEvent(OemKeyProtocol.KEY_R_VOICE_ASSIST,
            OemKeyProtocol.Press.LONG, OemKeyProtocol.ACTION_VOICE)
        assertFalse(executor.onOemKey(key))
    }

    @Test fun onlyBoundSafeTasksCanRunFromBroadcast() {
        val link = KeyActionResolver.Action(Prefs.ACTION_AUTOMATION, 0, "chosen")
        val task = ScheduledTask("chosen", ScheduledTasks.COND_BOOT, ScheduledTasks.ACTION_TTS, "提示")
        assertTrue(BroadcastActions.permits(link, task))
        assertFalse(BroadcastActions.permits(link, task.copy(id = "other")))
        for (kind in listOf(ScheduledTasks.ACTION_DRIVE_MODE, ScheduledTasks.ACTION_OPEN_WINDOWS,
            ScheduledTasks.ACTION_TRUNK_OPEN, ScheduledTasks.ACTION_CHILD_LOCK_OFF,
            ScheduledTasks.ACTION_PEDESTRIAN_OFF, ScheduledTasks.ACTION_URL, "UNKNOWN")) {
            assertFalse(BroadcastActions.permits(link, task.copy(action = kind)))
        }
        assertFalse(BroadcastActions.permits(KeyActionResolver.Action(Prefs.ACTION_DRIVE_MODE, 1)))
        assertTrue(BroadcastActions.permits(KeyActionResolver.Action(Prefs.ACTION_VOICE_ASSIST, 0)))
        assertTrue(BroadcastActions.permits(KeyActionResolver.Action(Prefs.ACTION_OPEN_APP, 0, "local.app")))
    }
}
