package com.cardesk.launcher.vehicle.leap

/**
 * 增程车的**能量模式**（极限纯电 / 纯电优先 / 燃油优先）。
 *
 * ## 为什么要单独一个对象
 *
 * 驾驶模式（经济 / 舒适 / 运动…）和能量模式是**两件事**：
 * 那台增程 C11 上，「驾驶模式」功能号 `570491136` 读回来是 253（厂商的读失败哨兵），
 * 所以状态栏那一格一直挂在兜底文案「待命」上；而**能量模式**是有状态键的
 * —— `Settings.Global.strCar1609`，读不需要任何权限（见 [LeapSpec.ST_POWER_MODE]）。
 *
 * ## 值域
 *
 * `strCar1609` 用的是枚举里 `f` 那一列（0/1/2），
 * **不是**广播 `type=POWER_MODE` 的 `state`（1/2/3）。两者差一位，
 * 混用会正好把「燃油优先」和「极限纯电」对调 —— 所以映射只在本对象里做一次，
 * 别的地方一律拿标签，不再自己算。
 *
 * 这里是纯 Kotlin（不碰 Android），可在 JVM 单测里覆盖。
 */
object EnergyMode {

    /** 纯电优先（`strCar1609 = 0`，广播 `state = 3`）。 */
    const val LABEL_EV = "纯电优先"

    /** 燃油优先（`strCar1609 = 1`，广播 `state = 2`）。**强制保电只能在这个模式下开**。 */
    const val LABEL_FUEL = "燃油优先"

    /** 极限纯电（`strCar1609 = 2`，广播 `state = 1`）。 */
    const val LABEL_EV_EXTREME = "极限纯电"

    /**
     * `strCar1609` 原始值 → 短标签；认不出（读不到 / 越界）返回 null。
     *
     * 越界值不猜：固件换成别的值域时宁可显示「待命」，也不要谎报一个模式。
     */
    fun labelForSetting(raw: Int?): String? = when (raw) {
        LeapSpec.POWER_SET_EV -> LABEL_EV
        LeapSpec.POWER_SET_FUEL -> LABEL_FUEL
        LeapSpec.POWER_SET_EV_EXTREME -> LABEL_EV_EXTREME
        else -> null
    }

    /**
     * 短标签 → `strCar1609` 值（给「按当前模式高亮 / 切模式」用）；认不出返回 null。
     */
    fun settingForLabel(label: String?): Int? = when (label) {
        LABEL_EV -> LeapSpec.POWER_SET_EV
        LABEL_FUEL -> LeapSpec.POWER_SET_FUEL
        LABEL_EV_EXTREME -> LeapSpec.POWER_SET_EV_EXTREME
        else -> null
    }

    /**
     * 短标签 → 广播 `state`（走 `tocarcontrol` 切模式时用）；认不出返回 null。
     *
     * 注意这里**不是**恒等映射：`纯电优先` 的 state 是 3、`极限纯电` 是 1。
     */
    fun broadcastStateForLabel(label: String?): Int? = when (label) {
        LABEL_EV -> LeapSpec.POWER_MODE_EV
        LABEL_FUEL -> LeapSpec.POWER_MODE_FUEL
        LABEL_EV_EXTREME -> LeapSpec.POWER_MODE_EV_EXTREME
        else -> null
    }
}
