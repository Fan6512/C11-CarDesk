package com.cardesk.launcher.vehicle.powertrain

/**
 * 动力类型：纯电 / 增程 / 未判定。
 *
 * 纯 Kotlin 模型（不依赖 Android），可在 JVM 单测直接覆盖。
 */
enum class PowertrainType(val storageId: String, val label: String) {
    BEV("bev", "纯电"),
    REEV("reev", "增程"),
    UNKNOWN("unknown", "未判定"),
    ;

    companion object {
        fun fromStorage(id: String?): PowertrainType = when (id) {
            BEV.storageId -> BEV
            REEV.storageId -> REEV
            else -> UNKNOWN
        }
    }
}

/**
 * 判定来源。优先级：`MANUAL > CLOUD_AUTO > LOCAL_AUTO > NONE`。
 */
enum class PowertrainSource(val storageId: String, val label: String, val priority: Int) {
    NONE("none", "未设置", 0),
    LOCAL_AUTO("local_auto", "本地自动识别", 1),
    CLOUD_AUTO("cloud_auto", "云端辅助识别", 2),
    MANUAL("manual", "手动选择", 3),
    ;

    companion object {
        fun fromStorage(id: String?): PowertrainSource = when (id) {
            LOCAL_AUTO.storageId -> LOCAL_AUTO
            CLOUD_AUTO.storageId -> CLOUD_AUTO
            MANUAL.storageId -> MANUAL
            else -> NONE
        }
    }
}

/** 当前持久化与门控使用的动力类型状态。 */
data class PowertrainState(
    val type: PowertrainType = PowertrainType.UNKNOWN,
    val source: PowertrainSource = PowertrainSource.NONE,
    val decidedAtMs: Long = 0L,
    val evidenceSummary: String = "",
) {
    val isKnown: Boolean get() = type != PowertrainType.UNKNOWN

    companion object {
        val UNKNOWN = PowertrainState()
    }
}
