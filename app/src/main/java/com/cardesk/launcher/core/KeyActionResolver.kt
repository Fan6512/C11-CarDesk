package com.cardesk.launcher.core

/**
 * 第218轮：**按键增强的动作解析**（纯逻辑，可 JVM 单测）。
 *
 * ## 这一层解决什么
 *
 * 设置里给每个「按键 × 手势」配了一个动作码（[Prefs.ACTION_*]），
 * 动作码里还可能带一个**驾驶模式目标**（切到舒适 / 运动 / 经济）。
 *
 * 这里负责把「哪个键、哪种手势」翻译成「做什么动作、切到哪个模式」。
 *
 * ## 为什么单独抽出来
 *
 * 这一层**不碰任何 Android API** ⇒ 可以直接 JVM 单测；
 * 而真正去写车控（切驾驶模式 / 开 360）在 `ui/KeyActionExecutor`，
 * 那边要车机通道，测不了。
 */
object KeyActionResolver {

    /**
     * 一个待执行的动作。
     *
     * @param action [Prefs.ACTION_NONE] / [Prefs.ACTION_DRIVE_MODE] / …
     * @param driveMode 动作是「切驾驶模式」时的目标模式值；其它动作为 0。
     * @param target 动作的字符串目标：`ACTION_OPEN_APP` 是包名、
     *        `ACTION_AUTOMATION` 是任务 id；其它动作为空串。
     */
    data class Action(
        val action: Int,
        val driveMode: Int,
        val target: String = "",
    ) {
        /** 是不是「什么都不做」。 */
        val isNone: Boolean get() = action == Prefs.ACTION_NONE

        /**
         * 配了动作但**目标缺**（选了「打开应用」却没选应用）。
         *
         * 这种不能当「无」放行 —— 用户是明确配了动作的，只是没选完；
         * 执行端会记一条日志，不做任何事。
         */
        val isIncomplete: Boolean
            get() = target.isBlank() &&
                (action == Prefs.ACTION_OPEN_APP || action == Prefs.ACTION_AUTOMATION)
    }

    /** 语音键：单击 / 双击 / 长按。 */
    enum class VoiceSlot { CLICK, DOUBLE, LONG }

    /**
     * 零跑方控的四个**双击**槽位（第三百三十二轮）。
     *
     * 车机对媒体键只发离散的「按了一下」，没有按下/抬起 ⇒ 判定双击靠两次按下的间隔；
     * 长按只有语音键有（车机自己判好发 `0x32`）。
     */
    enum class LeapSlot(val keyName: String, val label: String) {
        DBL_PREV("leap_dbl_prev", "双击 上一曲"),
        DBL_NEXT("leap_dbl_next", "双击 下一曲"),
        DBL_TOGGLE("leap_dbl_toggle", "双击 播放/暂停"),
        DBL_CUSTOM("leap_dbl_custom", "双击 自定义键"),
    }

    /**
     * 语音键某一种手势对应的动作。
     *
     * @param action 该手势配置的动作码
     * @param driveMode 该手势配置的驾驶模式目标
     */
    fun voice(prefs: Prefs, slot: VoiceSlot): Action {
        val action = when (slot) {
            VoiceSlot.CLICK -> prefs.voiceClickAction
            VoiceSlot.DOUBLE -> prefs.voiceDoubleAction
            VoiceSlot.LONG -> prefs.voiceLongAction
        }
        val mode = when (slot) {
            VoiceSlot.CLICK -> prefs.voiceClickMode
            VoiceSlot.DOUBLE -> prefs.voiceDoubleMode
            VoiceSlot.LONG -> prefs.voiceLongMode
        }
        val key = when (slot) {
            VoiceSlot.CLICK -> "voice_click"
            VoiceSlot.DOUBLE -> "voice_double"
            VoiceSlot.LONG -> "voice_long"
        }
        return Action(action, mode, prefs.keyTarget(key))
    }

    /** 零跑方控某个双击槽位对应的动作。 */
    fun leapDouble(prefs: Prefs, slot: LeapSlot): Action {
        val action = when (slot) {
            LeapSlot.DBL_PREV -> prefs.leapDblPrevAction
            LeapSlot.DBL_NEXT -> prefs.leapDblNextAction
            LeapSlot.DBL_TOGGLE -> prefs.leapDblToggleAction
            LeapSlot.DBL_CUSTOM -> prefs.leapDblCustomAction
        }
        return Action(action, prefs.keyMode(slot.keyName), prefs.keyTarget(slot.keyName))
    }

    /** 零跑方控槽位里是否至少配了一个**有效**动作（决定要不要挂起单击等双击窗）。 */
    fun leapDoubleConfigured(prefs: Prefs): Boolean =
        LeapSlot.values().any { !leapDouble(prefs, it).isNone }

    /**
     * 语音键的**候选 keyCode**。
     *
     * ## ⚠️ 为什么是「一组候选」而不是写死一个
     *
     * 「语音键」在不同车机上的 keyCode 并不统一：
     *
     * | keyCode | 常量 | 谁在用 |
     * |---|---|---|
     * | 108 | `KEYCODE_VOICE_ASSIST`（**Android 13 及以下**） | 本车（API 28）用它，多数车机也是它 |
     * | 231 | `KEYCODE_VOICE_ASSIST`（**Android 14 起改值**） | 新一点的系统 |
     * | 84 | `KEYCODE_SEARCH` | 一些车机把语音键映射成搜索键 |
     * | 204 | `KEYCODE_ASSIST` | 另一些车机用它 |
     * | 112 | `KEYCODE_VOICE_COMMAND` | 少数车机 |
     *
     * ## ⚠️⚠️ 为什么这里写**字面量**而不是 `KeyEvent.KEYCODE_VOICE_ASSIST`
     *
     * 本工程 compileSdk 是 34，而 **`KeyEvent.KEYCODE_VOICE_ASSIST` 在 Android 14 被改了值**：
     * 老系统是 **108**，Android 14 起变成 **231**。
     * ⇒ 源码里写 `KeyEvent.KEYCODE_VOICE_ASSIST` 会编译成 **231**，
     * 拿到 API 28 的车机上就**对不上真实按键**（车机发的是 108）。
     * ⇒ 这里只能写**字面量**，并且两个都收。
     *
     * 实车（领克 AAOS 820A）的真实 keyCode **未知** ⇒ 先把这五个都接上，
     * 同时把**所有到达桌面的 keyCode 记进日志**（见 `ui/KeyActionExecutor`），
     * 用户按一次语音键，诊断包里就能看到真实值，下一轮就能收窄。
     *
     * ⚠️ 风险：这些键码在别的场景可能另有含义（比如 `KEYCODE_SEARCH` 在导航里是搜索）。
     * 因此**只有「按键增强总开关」打开时**才接这些键，
     * 且接住之后**不再往下传**（不会触发系统默认行为）。
     *
     * 第三百一十五轮：候选表移到 [OemKeyProtocol.VOICE_KEY_CODES]（单一来源）——
     * 方控广播里语音键是**私有码 `200231`**，卡在 KeyEvent 通路的那份老清单里认不出来。
     */
    val VOICE_KEY_CODES: IntArray get() = OemKeyProtocol.VOICE_KEY_CODES

    /** 是否是候选语音键。 */
    fun isVoiceKey(keyCode: Int): Boolean = OemKeyProtocol.isVoiceKey(keyCode)

    /** 是不是本模块关心的按键（仅语音键；媒体键一律放行给车机/系统）。 */
    fun isHandled(keyCode: Int): Boolean = isVoiceKey(keyCode)
}
