package com.cardesk.launcher.vehicle.powertrain

/**
 * 运行时门控矩阵（`docs/02` §4）。
 *
 * 原则：**解析器与执行器代码全部保留**，只按当前 `PowertrainState` 决定
 * UI 显隐、按钮可用性与后台任务启停。
 * `UNKNOWN` 期间走安全模式：通用车况正常显示，燃油项与 ISS 后台任务保持关闭。
 */
data class PowertrainCapabilities(
    val showFuelPercent: Boolean,
    val showFuelRange: Boolean,
    val showCombinedRange: Boolean,
    val showAvgOil: Boolean,
    val showEnergyMode: Boolean,
    val showForceCharge: Boolean,
    val allowEnergyModeWrite: Boolean,
    val allowForceChargeWrite: Boolean,
    val showIss: Boolean,
    val issBackgroundAllowed: Boolean,
    /** 纯电续航两类车与 UNKNOWN 都显示。 */
    val showPureElectricRange: Boolean = true,
    /** SOC / 胎压 / 门窗 / 车速 / HVAC / 媒体 / 导航 / 360 始终可用。 */
    val allowCommonVehicleFeatures: Boolean = true,
    /** UNKNOWN 期间暂缓新增写驾驶模式（只读状态仍可看）。 */
    val allowDriveModeWrite: Boolean,
) {
    /** 强制保电只在增程且当前处于「燃油优先」（`strCar1609 == 1`）时可开。 */
    fun canEnableForceCharge(powerModeRaw: Int?): Boolean =
        allowForceChargeWrite && powerModeRaw == POWER_MODE_FUEL_SETTING

    fun energyModeWriteBlockedReason(): String? = when {
        allowEnergyModeWrite -> null
        else -> "当前动力类型未判定为增程，已隐藏并禁用能量模式切换"
    }

    fun forceChargeBlockedReason(powerModeRaw: Int?): String? = when {
        !allowForceChargeWrite -> "当前动力类型未判定为增程，已禁用强制保电"
        powerModeRaw != POWER_MODE_FUEL_SETTING -> "强制保电仅在「燃油优先」模式下可开启"
        else -> null
    }

    companion object {
        const val POWER_MODE_FUEL_SETTING = 1

        val BEV = PowertrainCapabilities(
            showFuelPercent = false,
            showFuelRange = false,
            showCombinedRange = false,
            showAvgOil = false,
            showEnergyMode = false,
            showForceCharge = false,
            allowEnergyModeWrite = false,
            allowForceChargeWrite = false,
            showIss = false,
            issBackgroundAllowed = false,
            allowDriveModeWrite = true,
        )

        val REEV = PowertrainCapabilities(
            showFuelPercent = true,
            showFuelRange = true,
            showCombinedRange = true,
            showAvgOil = true,
            showEnergyMode = true,
            showForceCharge = true,
            allowEnergyModeWrite = true,
            allowForceChargeWrite = true,
            showIss = true,
            issBackgroundAllowed = true,
            allowDriveModeWrite = true,
        )

        val UNKNOWN = PowertrainCapabilities(
            showFuelPercent = false,
            showFuelRange = false,
            showCombinedRange = false,
            showAvgOil = false,
            showEnergyMode = false,
            showForceCharge = false,
            allowEnergyModeWrite = false,
            allowForceChargeWrite = false,
            showIss = false,
            issBackgroundAllowed = false,
            allowDriveModeWrite = false,
        )

        fun forType(type: PowertrainType): PowertrainCapabilities = when (type) {
            PowertrainType.BEV -> BEV
            PowertrainType.REEV -> REEV
            PowertrainType.UNKNOWN -> UNKNOWN
        }

        fun from(state: PowertrainState): PowertrainCapabilities = forType(state.type)
    }
}
