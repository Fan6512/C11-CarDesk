package com.cardesk.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 第218轮：**按键增强的动作解析**。
 *
 * 覆盖「哪个键、哪种手势 → 做什么动作」这一层的映射，
 * 以及「哪些 keyCode 归本模块管」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyActionResolverTest {

    private fun prefs(): Prefs = Prefs(RuntimeEnvironment.getApplication())

    @Test
    fun `语音键三种手势分别取各自的配置`() {
        val p = prefs()
        p.voiceClickAction = Prefs.ACTION_DRIVE_MODE
        p.voiceDoubleAction = Prefs.ACTION_360_TOGGLE
        p.voiceLongAction = Prefs.ACTION_VOICE_ASSIST

        assertEquals(
            Prefs.ACTION_DRIVE_MODE,
            KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.CLICK).action,
        )
        assertEquals(
            Prefs.ACTION_360_TOGGLE,
            KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.DOUBLE).action,
        )
        assertEquals(
            Prefs.ACTION_VOICE_ASSIST,
            KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.LONG).action,
        )
    }

    @Test
    fun `语音键动作带着自己的驾驶模式目标`() {
        val p = prefs()
        p.voiceClickAction = Prefs.ACTION_DRIVE_MODE
        p.voiceClickMode = 570491139
        val a = KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.CLICK)
        assertEquals(Prefs.ACTION_DRIVE_MODE, a.action)
        assertEquals(570491139, a.driveMode)
    }

    @Test
    fun `默认全是无动作`() {
        val p = prefs()
        assertTrue(KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.CLICK).isNone)
        assertTrue(KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.DOUBLE).isNone)
        assertTrue(KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.LONG).isNone)
    }

    @Test
    fun `语音键候选 keyCode 包含 AOSP 标准的 108`() {
        assertTrue(KeyActionResolver.isVoiceKey(108))
        assertTrue(KeyActionResolver.isVoiceKey(84))
        assertTrue(KeyActionResolver.isVoiceKey(204))
        assertTrue(KeyActionResolver.isVoiceKey(112))
        assertFalse(KeyActionResolver.isVoiceKey(4))
    }

    /**
     * Android 14 起 `KeyEvent.KEYCODE_VOICE_ASSIST` 从 108 改成了 231。
     *
     * ⚠️ 本车（API 28）发的是 108，但新系统的语音键是 231 ⇒ 两个都得在候选表里。
     * （源码里**不能**写 `KeyEvent.KEYCODE_VOICE_ASSIST` —— compileSdk 34 上它是 231。）
     */
    @Test
    fun `语音键候选 keyCode 同时包含 Android14 的新值 231`() {
        assertTrue(KeyActionResolver.isVoiceKey(231))
        assertTrue(KeyActionResolver.isHandled(231))
    }

    @Test
    fun `只管语音键且媒体键不再拦截`() {
        assertTrue(KeyActionResolver.isHandled(108))
        assertFalse(KeyActionResolver.isHandled(87))
        assertFalse(KeyActionResolver.isHandled(88))
        assertFalse(KeyActionResolver.isHandled(200087))
        assertFalse(KeyActionResolver.isHandled(200088))
        assertFalse(KeyActionResolver.isHandled(4)) // BACK
        assertFalse(KeyActionResolver.isHandled(66)) // ENTER
    }

    // ------------------------------------------------ 零跑方控双击（第三百三十二轮）

    @Test
    fun `零跑四个双击槽位各取各的配置与目标`() {
        val p = prefs()
        p.leapDblPrevAction = Prefs.ACTION_OPEN_APP
        p.setKeyTarget("leap_dbl_prev", "com.tencent.qqmusic")
        p.leapDblNextAction = Prefs.ACTION_AUTOMATION
        p.setKeyTarget("leap_dbl_next", "task-42")
        p.leapDblToggleAction = Prefs.ACTION_360_TOGGLE
        p.leapDblCustomAction = Prefs.ACTION_NONE

        val prev = KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_PREV)
        assertEquals(Prefs.ACTION_OPEN_APP, prev.action)
        assertEquals("com.tencent.qqmusic", prev.target)

        val next = KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_NEXT)
        assertEquals(Prefs.ACTION_AUTOMATION, next.action)
        assertEquals("task-42", next.target)

        assertEquals(
            Prefs.ACTION_360_TOGGLE,
            KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_TOGGLE).action,
        )
        assertTrue(
            KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_CUSTOM).isNone,
        )
    }

    @Test
    fun `默认四个槽位都是无_所以双击不会拖慢单击`() {
        val p = prefs()
        assertFalse(KeyActionResolver.leapDoubleConfigured(p))
        assertTrue(KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_PREV).isNone)
    }

    @Test
    fun `选了打开应用却没选应用时算目标缺失`() {
        val p = prefs()
        p.leapDblPrevAction = Prefs.ACTION_OPEN_APP
        val action = KeyActionResolver.leapDouble(p, KeyActionResolver.LeapSlot.DBL_PREV)
        assertFalse("配了动作就不能当「无」放行", action.isNone)
        assertTrue("但目标没填，执行端要提示", action.isIncomplete)
    }

    @Test
    fun `语音键长按也能携带打开应用的目标`() {
        val p = prefs()
        p.voiceLongAction = Prefs.ACTION_OPEN_APP
        p.setKeyTarget("voice_long", "com.tencent.qqmusic")
        val action = KeyActionResolver.voice(p, KeyActionResolver.VoiceSlot.LONG)
        assertEquals(Prefs.ACTION_OPEN_APP, action.action)
        assertEquals("com.tencent.qqmusic", action.target)
        assertFalse(action.isIncomplete)
    }
}
