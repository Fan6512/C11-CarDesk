package com.cardesk.launcher.core.wheel

/**
 * 零跑 C11 的**方控广播协议**（纯逻辑，不 import Android ⇒ 可 JVM 单测）。
 *
 * ## 为什么另开一份协议
 *
 * 桌面原来的 `core/OemKeyProtocol` 走的是 ECarx（820A 领克）那套
 * `ecarx.extra.ECARX_KEY_EVENT_TYPE`。这台零跑**根本不发那些 action** ——
 * 它发的是下面这三条，extras 只有 `value`（int）：
 *
 * ```
 * com.leapmotor.action.METER.CTRL
 * com.leapmotor.action.METER_CTRL
 * com.leapmotor.action.STEERING_WHEEL
 * ```
 *
 * 取值表与原版 `Core` / `GuardService.onCtrl` 完全一致（逆向 `com.findn.wheelmaster` 1.74.0）：
 *
 * | value | 含义 | 处理 |
 * |---|---|---|
 * | 1 | 上一首 | 投递 KEYCODE_MEDIA_PREVIOUS(88) |
 * | 2 | 下一首 | 投递 KEYCODE_MEDIA_NEXT(87) |
 * | 3 | 播放/暂停 | 投递 KEYCODE_MEDIA_PLAY_PAUSE(85) |
 * | 50 (0x32) | 语音键**长按** | 交给按键增强的长按槽位 |
 * | 51 (0x33) | 语音键**双击** | 交给按键增强的双击槽位 |
 * | 48 (0x30) | 语音键松手 | 忽略 |
 * | 其它 | 松手 / 未知 | 忽略 |
 *
 * ## 没有「单击」
 *
 * 车机对语音键的**单击**是自己处理的（直接唤起原厂语音助手），根本不会广播出来。
 * 所以我们只能接管「双击」「长按」—— 这一点与原版一致，设置页里也这么说。
 *
 * ## 去重窗口 350 ms
 *
 * 同一条 value 在 350ms 内重复到达就丢掉：车机在一次按压里会连发好几帧
 * （`METER.CTRL` 与 `METER_CTRL` 两个 action 同时发的情况也有）。
 */
object WheelProtocol {

    /** 主 action。 */
    const val ACT_CTRL = "com.leapmotor.action.METER.CTRL"

    /** 同一个事件的第二种拼法（下划线版）。 */
    const val ACT_CTRL2 = "com.leapmotor.action.METER_CTRL"

    /** 同一个事件的第三种拼法。 */
    const val ACT_STEERING = "com.leapmotor.action.STEERING_WHEEL"

    /** 需要注册的全部 action。 */
    val ACTIONS: List<String> = listOf(ACT_CTRL, ACT_CTRL2, ACT_STEERING)

    /** extras：按键值（int，优先）。 */
    const val EXTRA_VALUE = "value"

    /** extras：键码（int，`value` 取不到时的退路）。 */
    const val EXTRA_KEYCODE = "keyCode"

    /** 语音键松手。 */
    const val V_VOICE_UP = 0x30

    /** 语音键长按。 */
    const val V_VOICE_HOLD = 0x32

    /** 语音键双击。 */
    const val V_VOICE_DBL = 0x33

    /** 上一首。 */
    const val V_PREV = 1

    /** 下一首。 */
    const val V_NEXT = 2

    /** 播放 / 暂停。 */
    const val V_TOGGLE = 3

    /** 同一条 value 的去重窗口（毫秒，原版 `0x15e`）。 */
    const val DEDUPE_MS = 350L

    /** 标准媒体键码：上一首。 */
    const val KEY_PREVIOUS = 88

    /** 标准媒体键码：下一首。 */
    const val KEY_NEXT = 87

    /** 标准媒体键码：播放 / 暂停。 */
    const val KEY_PLAY_PAUSE = 85

    /** 一次方控按键的语义。 */
    enum class Act {
        /** 上一首。 */
        PREV,

        /** 下一首。 */
        NEXT,

        /** 播放 / 暂停切换。 */
        TOGGLE,

        /** 语音键长按。 */
        VOICE_LONG,

        /** 语音键双击。 */
        VOICE_DOUBLE,

        /**
         * 自定义键（第三百三十二轮）。
         *
         * 不是靠固定 value 认出来的：各家固件给这颗键发的值不一样，手上没有实车抓包，
         * 所以由用户在设置页「学习」一次把值记下来（[com.cardesk.launcher.core.Prefs.leapCustomValue]）。
         */
        CUSTOM,

        /** 松手 / 未知：什么都不做。 */
        IGNORE,
    }

    /** 是否是本协议认识的 action。 */
    fun isWheelAction(action: String?): Boolean = action != null && ACTIONS.contains(action)

    /**
     * value → 语义。
     *
     * `keyCode` 只在 `value` 缺失（< 0）时用：部分固件只塞 `keyCode`。
     */
    fun actOf(value: Int, keyCode: Int = -1): Act {
        val v = if (value >= 0) value else keyCode
        return when (v) {
            V_PREV -> Act.PREV
            V_NEXT -> Act.NEXT
            V_TOGGLE -> Act.TOGGLE
            V_VOICE_HOLD -> Act.VOICE_LONG
            V_VOICE_DBL -> Act.VOICE_DOUBLE
            else -> Act.IGNORE
        }
    }

    /** 语义 → 标准媒体键码（语音键 / 自定义键 / 忽略返回 0）。 */
    fun keyCodeOf(act: Act): Int = when (act) {
        Act.PREV -> KEY_PREVIOUS
        Act.NEXT -> KEY_NEXT
        Act.TOGGLE -> KEY_PLAY_PAUSE
        else -> 0
    }

    /** 语义 → 人读的名字（日志 / 设置页那行「最近按键」用）。 */
    fun nameOf(act: Act): String = when (act) {
        Act.PREV -> "上一首"
        Act.NEXT -> "下一首"
        Act.TOGGLE -> "播放/暂停"
        Act.VOICE_LONG -> "语音键长按"
        Act.VOICE_DOUBLE -> "语音键双击"
        Act.CUSTOM -> "自定义键"
        Act.IGNORE -> "忽略"
    }

    /** 一次按键事件 → 设置页诊断行文字。 */
    fun describe(value: Int, act: Act): String =
        if (act == Act.IGNORE) "value=$value（忽略）" else "value=$value · ${nameOf(act)}"
}
