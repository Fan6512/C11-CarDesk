package com.cardesk.launcher.core

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 计划任务模型， `TaskScheduler.ScheduledTask`
 *
 *
 * ## 持久化格式
 *
 * 存的是 **JSON 数组**
 * 字段名固定：`id` / `condition` / `delaySeconds` / `action` / `target` / `enabled` /
 * `threshold` / `cooldownSeconds` / `repeatCount`。
 * 本应用早期用竖线文本存，两边互读即崩，所以改成同样的 JSON 数组；
 * 老数据仍能读（读不出来就当空）。
 *
 * ## 取值
 *
 * - `condition`：`BOOT_COMPLETE`（开机后）/ `LAUNCH_OPEN`（进入桌面后）
 * - `action`：`OPEN_APP` / `OPEN_URL` / `HOTSPOT_ON` / `HOTSPOT_OFF`
 * - `delaySeconds`：0..30（滑杆上限 30 秒）
 */
data class ScheduledTask(
    val id: String,
    val condition: String,
    val action: String = ScheduledTasks.ACTION_APP,
    val target: String = "",
    val delaySeconds: Int = ScheduledTasks.DELAY_DEFAULT,
    val enabled: Boolean = true,
    val threshold: Float = 0f,
    val cooldownSeconds: Int = ScheduledTasks.COOLDOWN_DEFAULT,
    /**
     * 一次触发后执行动作的次数。
     *
     * `1` = 只执行一次（默认，兼容旧任务）；`0` = 无限循环；
     * 其它正整数 = 执行 N 次。多次执行按 [ScheduledTasks.REPEAT_INTERVAL_MS] 间隔下发。
     */
    val repeatCount: Int = ScheduledTasks.REPEAT_ONCE,
) {
    /** 单任务 JSON 对象。 */
    fun toJson(): MutableMap<String, Any?> = linkedMapOf(
        "id" to id,
        "condition" to condition,
        "delaySeconds" to delaySeconds.coerceIn(0, ScheduledTasks.DELAY_MAX),
        "action" to action,
        "target" to target,
        "enabled" to enabled,
        "threshold" to threshold.toDouble(),
        "cooldownSeconds" to cooldownSeconds.coerceAtLeast(0),
        "repeatCount" to repeatCount.coerceIn(0, ScheduledTasks.REPEAT_MAX),
    )

    /** 单任务 JSON 字符串。 */
    fun encode(): String = JsonLite.write(toJson())

    companion object {
        /** 本应用 0.x 的竖线文本格式（`id|condition|action|target|delay|enabled`），只用于读旧数据。 */
        fun decode(line: String): ScheduledTask? {
            val p = line.split('|')
            if (p.size < 4) return null
            return ScheduledTask(
                id = ScheduledTasks.unesc(p[0]).ifBlank { return null },
                condition = ScheduledTasks.unesc(p[1]).let {
                    if (it == ScheduledTasks.COND_LAUNCH) ScheduledTasks.COND_LAUNCH else ScheduledTasks.COND_BOOT
                },
                action = ScheduledTasks.unesc(p[2]).ifBlank { ScheduledTasks.ACTION_APP },
                target = ScheduledTasks.unesc(p[3]),
                delaySeconds = p.getOrNull(4)?.toIntOrNull()?.coerceIn(0, ScheduledTasks.DELAY_MAX)
                    ?: ScheduledTasks.DELAY_DEFAULT,
                enabled = p.getOrNull(5) != "0",
            )
        }
    }
}

object ScheduledTasks {

    /** 安全敏感任务不得由计划或快捷自动执行入口下发。 */
    fun isAutomaticActionAllowed(action: String): Boolean =
        action != ACTION_PEDESTRIAN_OFF && action != ACTION_DRIVE_MODE

    const val COND_BOOT = "BOOT_COMPLETE"
    const val COND_LAUNCH = "LAUNCH_OPEN"
    const val COND_TEMP_LT = "TEMP_LT"
    const val COND_TEMP_GT = "TEMP_GT"
    const val COND_AQI_GT = "AQI_GT"
    const val COND_AQI_LT = "AQI_LT"
    const val COND_PM25_GT = "PM25_GT"
    const val COND_SPEED_GT = "SPEED_GT"
    const val COND_VOLTAGE_LT = "VOLTAGE_LT"
    const val COND_NIGHT_ON = "NIGHT_ON"
    const val COND_DAY_ON = "DAY_ON"
    const val COND_IGNITION_OFF = "IGNITION_OFF"

    /**
     * 车辆上锁（边沿）。
     *
     * 2.0.41 起以真实锁车信号为主：SomeIP `9144 BCM_VEHLOCKSTS` / XML `carLock`
     * （`LeapState.locked` 由 false → true 那一下触发）；锁信号缺失时才退回
     * 点火「离车（ABANDON）」，兼容老固件。之前只认点火状态，所以「上锁」
     * 在没熄火落锁、或中途开关过车门时会漏触发。
     */
    const val COND_LOCK_CAR = "LOCK_CAR"

    /**
     * 车辆解锁（边沿）。
     *
     * 与 [COND_LOCK_CAR] 互补：`LeapState.locked` 由 true → false 那一下触发；
     * 锁信号缺失时退回「点火从离车回到其它状态」（ABANDON → INACTIVE/CONVENIENCE…）。
     * 用来做「解锁 → 关童锁 / 开通风」这类进场动作。
     */
    const val COND_UNLOCK_CAR = "UNLOCK_CAR"

    // —— 2.0.23：按车友那套自动任务补的车身/座舱条件 ——

    /** 任一车门打开（边沿）。 */
    const val COND_DOOR_OPEN = "DOOR_OPEN"

    /** 后备箱打开（边沿）。 */
    const val COND_TRUNK_OPEN = "TRUNK_OPEN"

    /** 任一车窗打开（边沿）。 */
    const val COND_WINDOW_OPEN = "WINDOW_OPEN"

    /** 挡位等于（`target` = `P` / `R` / `N` / `D`）。 */
    const val COND_GEAR_EQ = "GEAR_EQ"

    /** 车速低于（阈值，km/h）。 */
    const val COND_SPEED_LT = "SPEED_LT"

    /** 空调已经开着（边沿，`A/C` 或鼓风机通电都算）。 */
    const val COND_AC_ON = "AC_ON"

    /** 主驾座椅加热已开（边沿）。 */
    const val COND_SEAT_HEAT_ON = "SEAT_HEAT_ON"

    /** 驾驶模式等于（`target` = `0/1/2/4/5`，见 `LeapSpec.MODE_*`）。 */
    const val COND_DRIVE_MODE_EQ = "DRIVE_MODE_EQ"

    /** 处于时间段内（`target` = `HH:MM-HH:MM`，进入区间的那一下触发）。 */
    const val COND_TIME_RANGE = "TIME_RANGE"

    /** 电量/油量百分比低于（阈值，%）。 */
    const val COND_FUEL_LT = "FUEL_LT"

    // —— 2.0.25 新增条件（对照参照 App 的 vflow.condition 家族，按「我们读得到」筛出来的） ——

    /** 车门全关（从开着的状态关上那一下触发）。 */
    const val COND_DOOR_CLOSE = "DOOR_CLOSE"

    /** 后备箱关上。 */
    const val COND_TRUNK_CLOSE = "TRUNK_CLOSE"

    /** 车辆静止（车速 ≤ 1 km/h，例如等红灯、到目的地）。 */
    const val COND_SPEED_ZERO = "SPEED_ZERO"

    /** 正在充电。 */
    const val COND_CHARGING = "CHARGING"

    /** 已锁车（静态状态，不是「刚锁车」那一下；要边沿用 [COND_LOCK_CAR]）。 */
    const val COND_LOCKED = "LOCKED"

    /** 电量高于（%）。 */
    const val COND_SOC_GT = "SOC_GT"

    /** 剩余续航低于（km）。 */
    const val COND_RANGE_LT = "RANGE_LT"

    /** 主驾座椅通风开着（档位 > 0）。 */
    const val COND_SEAT_VENT_ON = "SEAT_VENT_ON"

    /** 原车氛围灯开着。 */
    const val COND_AMBIENT_ON = "AMBIENT_ON_STATE"

    /** 后视镜加热开着。 */
    const val COND_MIRROR_HEAT_ON = "MIRROR_HEAT_ON"

    /** 儿童锁开着。 */
    const val COND_CHILD_LOCK_ON = "CHILD_LOCK_ON"

    /** 周末 / 工作日（`target` = `weekend` / `weekday`）。 */
    const val COND_WEEKDAY = "WEEKDAY_EQ"

    const val ACTION_APP = "OPEN_APP"
    const val ACTION_URL = "OPEN_URL"
    const val ACTION_HOTSPOT_ON = "HOTSPOT_ON"
    const val ACTION_HOTSPOT_OFF = "HOTSPOT_OFF"
    const val ACTION_SEAT_HEAT_DRIVER = "SEAT_HEAT_DRIVER"
    const val ACTION_SEAT_HEAT_PASSENGER = "SEAT_HEAT_PASSENGER"
    const val ACTION_SEAT_VENT_DRIVER = "SEAT_VENT_DRIVER"
    const val ACTION_CIRC_INNER = "CIRC_INNER"
    const val ACTION_CIRC_OUTSIDE = "CIRC_OUTSIDE"
    const val ACTION_HVAC_AC_ON = "HVAC_AC_ON"
    const val ACTION_HVAC_AUTO_ON = "HVAC_AUTO_ON"
    const val ACTION_AMBIENT_ON = "AMBIENT_ON"
    const val ACTION_AMBIENT_OFF = "AMBIENT_OFF"
    const val ACTION_CLOSE_WINDOWS = "CLOSE_WINDOWS"

    // —— 2.0.23 新增动作 ——

    /** 副驾座椅通风（主驾/副驾加热通风四路齐了）。 */
    const val ACTION_SEAT_VENT_PASSENGER = "SEAT_VENT_PASSENGER"

    /** 空调总电源开 / 关。 */
    const val ACTION_HVAC_POWER_ON = "HVAC_POWER_ON"
    const val ACTION_HVAC_POWER_OFF = "HVAC_POWER_OFF"

    /** 关 A/C（保留鼓风机）。 */
    const val ACTION_HVAC_AC_OFF = "HVAC_AC_OFF"

    /** 主驾温度设为固定值（`target` = `"24"` / `"24.5"`）。 */
    const val ACTION_SET_TEMP_DRIVER = "SET_TEMP_DRIVER"

    /** 切驾驶模式（`target` = `0/1/2/4/5`）。 */
    const val ACTION_DRIVE_MODE = "DRIVE_MODE"

    /** 后备箱开 / 关（语义通道，车机可能会弹确认）。 */
    const val ACTION_TRUNK_OPEN = "TRUNK_OPEN"
    const val ACTION_TRUNK_CLOSE = "TRUNK_CLOSE"

    /** 打开四扇车窗（透气档）。 */
    const val ACTION_OPEN_WINDOWS = "OPEN_WINDOWS"

    /** 无线开关。 */
    const val ACTION_WIFI_ON = "WIFI_ON"
    const val ACTION_WIFI_OFF = "WIFI_OFF"
    const val ACTION_BLUETOOTH_ON = "BLUETOOTH_ON"
    const val ACTION_BLUETOOTH_OFF = "BLUETOOTH_OFF"

    /** 语音播报（`target` = 要说的话；车机 TTS 不可用时静默跳过）。 */
    const val ACTION_TTS = "TTS"

    // —— 2.0.25 新增动作（全部有真实通道，不是占位） ——

    /** 行人警示音开 / 关（`PEDESTRIANS_ALERT` 广播；这台车 `tocarcontrol` 能过）。 */
    const val ACTION_PEDESTRIAN_OFF = "PEDESTRIAN_OFF"
    const val ACTION_PEDESTRIAN_ON = "PEDESTRIAN_ON"

    /** 儿童锁 / 车窗锁。 */
    const val ACTION_CHILD_LOCK_ON = "CHILD_LOCK_ON_ACT"
    const val ACTION_CHILD_LOCK_OFF = "CHILD_LOCK_OFF_ACT"
    const val ACTION_WINDOW_LOCK_ON = "WINDOW_LOCK_ON_ACT"
    const val ACTION_WINDOW_LOCK_OFF = "WINDOW_LOCK_OFF_ACT"

    /** 后视镜折叠（瞬时）/ 加热开·关。 */
    const val ACTION_MIRROR_FOLD = "MIRROR_FOLD"
    const val ACTION_MIRROR_HEAT_ON = "MIRROR_HEAT_ON_ACT"
    const val ACTION_MIRROR_HEAT_OFF = "MIRROR_HEAT_OFF_ACT"

    /** 雨刷维护位（瞬时）。 */
    const val ACTION_WIPER_MAINT = "WIPER_MAINT"

    /** 灯光：全关 / 自动 / 近光开·关 / 后雾灯开·关。 */
    const val ACTION_LIGHT_OFF = "LIGHT_OFF"
    const val ACTION_LIGHT_AUTO = "LIGHT_AUTO"
    const val ACTION_LIGHT_LOW_ON = "LIGHT_LOW_ON"
    const val ACTION_LIGHT_LOW_OFF = "LIGHT_LOW_OFF"
    const val ACTION_LIGHT_REAR_FOG_ON = "LIGHT_REAR_FOG_ON"
    const val ACTION_LIGHT_REAR_FOG_OFF = "LIGHT_REAR_FOG_OFF"

    /** 场景：守护 / 小憩 / 露营 / 省电 / 哨兵。 */
    const val ACTION_SCENE_GUARD = "SCENE_GUARD"
    const val ACTION_SCENE_REST = "SCENE_REST"
    const val ACTION_SCENE_CAMPING = "SCENE_CAMPING"
    const val ACTION_SCENE_POWER_SAVE = "SCENE_POWER_SAVE"
    const val ACTION_SCENE_SENTINEL_ON = "SCENE_SENTINEL_ON"
    const val ACTION_SCENE_SENTINEL_OFF = "SCENE_SENTINEL_OFF"

    /** 空调：关 AUTO / 最大制冷 / 设定副驾温度 / 风量 / 后除霜。 */
    const val ACTION_HVAC_AUTO_OFF = "HVAC_AUTO_OFF"
    const val ACTION_HVAC_MAX = "HVAC_MAX"
    const val ACTION_SET_TEMP_PASSENGER = "SET_TEMP_PASSENGER"
    const val ACTION_SET_FAN = "SET_FAN"
    const val ACTION_DEFROST_REAR_ON = "DEFROST_REAR_ON"
    const val ACTION_DEFROST_REAR_OFF = "DEFROST_REAR_OFF"

    /** 系统：切白天 / 夜间、回桌面。 */
    const val ACTION_DAY_MODE = "DAY_MODE"
    const val ACTION_NIGHT_MODE = "NIGHT_MODE"
    const val ACTION_BACK_HOME = "BACK_HOME"

    /**
     * 强制保电开 / 关（2.0.26，增程专属）。
     *
     * 车机的硬性前置：**只有燃油优先模式下才允许打开**，
     * 所以「开启」这条动作会**先切燃油优先、再开强制保电**（一次动作做两步）。
     * 通道：`tocarcontrol` + `type=MANDATORY_POWER_PROTECTION`；状态键 `strCar1621`。
     */
    const val ACTION_FORCE_CHARGE_ON = "FORCE_CHARGE_ON"
    const val ACTION_FORCE_CHARGE_OFF = "FORCE_CHARGE_OFF"

    /** 能量模式：燃油优先 / 纯电优先（只切模式，不动强制保电开关）。 */
    const val ACTION_ENERGY_MODE_FUEL = "ENERGY_MODE_FUEL"
    const val ACTION_ENERGY_MODE_EV = "ENERGY_MODE_EV"

    /** 延迟上限（秒）。2.0.25 从 30 放到 300 —— 预置任务要「开机 45 秒后」。 */
    const val DELAY_MAX = 300

    /** 编辑器默认延迟 8 秒（`draftDelay = 8`）。 */
    const val DELAY_DEFAULT = 8

    /** 传感器条件默认冷却时间（秒）。 */
    const val COOLDOWN_DEFAULT = 300

    /** 熄火/锁车等离散状态事件默认防抖冷却时间（秒）。 */
    const val COOLDOWN_POWER_EVENT = 10

    /** 循环次数：只执行一次（旧任务缺字段时的默认值）。 */
    const val REPEAT_ONCE = 1

    /** 循环次数：无限（条件不成立、任务停用或删除时停止）。 */
    const val REPEAT_INFINITE = 0

    /** 循环次数上限，防止手滑写出一个永远停不下来的超大数字。 */
    const val REPEAT_MAX = 99

    /** 多次执行之间的间隔；1 秒足够让车控通道逐条处理。 */
    const val REPEAT_INTERVAL_MS = 1_000L

    /** 循环次数展示：`1` → `1 次`，`0` → `无限`。 */
    fun repeatLabel(count: Int): String = when {
        count <= REPEAT_INFINITE -> "无限"
        count == REPEAT_ONCE -> "1 次"
        else -> "$count 次"
    }

    /**
     * 这个条件是不是「持续成立」的（而不是一次性边沿）。
     *
     * 无限循环只对持续条件自动收尾：挡位离开 D、温度回升、门关上……
     * 熄火/锁车这类边沿条件没有「现在仍成立」的语义，只能由用户停用任务来停。
     */
    fun isLevelCondition(condition: String): Boolean =
        !isStartupCondition(condition) &&
            condition != COND_IGNITION_OFF &&
            condition != COND_LOCK_CAR &&
            condition != COND_UNLOCK_CAR

    /** 上锁 / 解锁这类「只在这一下成立」的锁车边沿条件。 */
    fun isLockEdgeCondition(condition: String): Boolean =
        condition == COND_LOCK_CAR || condition == COND_UNLOCK_CAR

    const val KEY = "scheduled_tasks_json"

    /** 预置任务是否已经自动播种过（只播一次，用户删掉后不会自己长回来）。 */
    const val KEY_PRESETS_SEEDED = "tasks_presets_seeded"

    /** 开机自动热点（`hotspot_boot_auto`）。 */
    const val KEY_HOTSPOT_AUTO = "hotspot_boot_auto"

    private val KNOWN_CONDITIONS = setOf(
        COND_BOOT, COND_LAUNCH,
        COND_TEMP_LT, COND_TEMP_GT,
        COND_AQI_GT, COND_AQI_LT,
        COND_PM25_GT, COND_SPEED_GT, COND_VOLTAGE_LT,
        COND_NIGHT_ON, COND_DAY_ON,
        COND_IGNITION_OFF, COND_LOCK_CAR, COND_UNLOCK_CAR,
        COND_DOOR_OPEN, COND_TRUNK_OPEN, COND_WINDOW_OPEN,
        COND_GEAR_EQ, COND_SPEED_LT, COND_AC_ON, COND_SEAT_HEAT_ON,
        COND_DRIVE_MODE_EQ, COND_TIME_RANGE, COND_FUEL_LT,
        COND_DOOR_CLOSE, COND_TRUNK_CLOSE, COND_SPEED_ZERO, COND_CHARGING,
        COND_LOCKED, COND_SOC_GT, COND_RANGE_LT, COND_SEAT_VENT_ON,
        COND_AMBIENT_ON, COND_MIRROR_HEAT_ON, COND_CHILD_LOCK_ON, COND_WEEKDAY,
    )

    fun isStartupCondition(condition: String): Boolean =
        condition == COND_BOOT || condition == COND_LAUNCH

    fun defaultCooldown(condition: String): Int = when (condition) {
        // 挡位是「每次换挡一个独立事件」：D→N→D 必须各触发一次。
        // 以前这里跟熄火/锁车共用 10 秒防抖，快速换挡时后一次边沿会被吞掉。
        COND_GEAR_EQ -> 0
        COND_IGNITION_OFF, COND_LOCK_CAR, COND_UNLOCK_CAR,
        COND_DOOR_OPEN, COND_TRUNK_OPEN, COND_WINDOW_OPEN,
        COND_DRIVE_MODE_EQ, COND_TIME_RANGE,
        COND_DOOR_CLOSE, COND_TRUNK_CLOSE, COND_SPEED_ZERO, COND_CHARGING,
        COND_SPEED_LT, COND_SOC_GT, COND_RANGE_LT, COND_WEEKDAY,
        COND_AC_ON, COND_SEAT_HEAT_ON -> COOLDOWN_POWER_EVENT
        else -> COOLDOWN_DEFAULT
    }

    fun needsThreshold(condition: String): Boolean = condition in setOf(
        COND_TEMP_LT, COND_TEMP_GT,
        COND_AQI_GT, COND_AQI_LT,
        COND_PM25_GT, COND_SPEED_GT, COND_SPEED_LT, COND_VOLTAGE_LT,
        COND_FUEL_LT, COND_SOC_GT, COND_RANGE_LT,
    )

    /**
     * 这个条件的「目标值」要用户自己选（挡位 / 时间段 / 驾驶模式），
     * 而不是拖一个数值阈值 —— 编辑器据此显示对应的选择器，不用阈值滑杆。
     */
    fun needsChoice(condition: String): Boolean = condition == COND_GEAR_EQ ||
        condition == COND_TIME_RANGE || condition == COND_DRIVE_MODE_EQ ||
        condition == COND_WEEKDAY

    fun defaultThreshold(condition: String): Float = when (condition) {
        COND_TEMP_LT -> 10f
        COND_TEMP_GT -> 28f
        COND_AQI_GT -> 100f
        COND_AQI_LT -> 50f
        COND_PM25_GT -> 75f
        COND_SPEED_GT -> 80f
        COND_SPEED_LT -> 20f
        COND_VOLTAGE_LT -> 11.8f
        COND_FUEL_LT -> 20f
        COND_SOC_GT -> 80f
        COND_RANGE_LT -> 100f
        else -> 0f
    }

    fun thresholdStep(condition: String): Float = when (condition) {
        COND_TEMP_LT, COND_TEMP_GT -> 1f
        COND_AQI_GT, COND_AQI_LT, COND_PM25_GT -> 10f
        COND_SPEED_GT, COND_SPEED_LT -> 5f
        COND_VOLTAGE_LT -> 0.2f
        COND_FUEL_LT, COND_SOC_GT -> 5f
        COND_RANGE_LT -> 10f
        else -> 1f
    }

    fun thresholdUnit(condition: String): String = when (condition) {
        COND_TEMP_LT, COND_TEMP_GT -> "℃"
        COND_SPEED_GT, COND_SPEED_LT -> "km/h"
        COND_VOLTAGE_LT -> "V"
        COND_FUEL_LT, COND_SOC_GT -> "%"
        COND_RANGE_LT -> "km"
        else -> ""
    }

    fun formatThreshold(condition: String, value: Float): String = when (condition) {
        COND_VOLTAGE_LT -> String.format(java.util.Locale.US, "%.1f", value)
        COND_TEMP_LT, COND_TEMP_GT -> if (value % 1f == 0f) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)
        else -> Math.round(value).toString()
    }

    fun isSeatAction(action: String): Boolean =
        action == ACTION_SEAT_HEAT_DRIVER || action == ACTION_SEAT_HEAT_PASSENGER ||
            action == ACTION_SEAT_VENT_DRIVER || action == ACTION_SEAT_VENT_PASSENGER

    /**
     * 任务条件的编辑器文案。
     */
    fun conditions(): List<Pair<String, String>> = listOf(
        COND_BOOT to "开机完成后",
        COND_LAUNCH to "进入桌面后",
        COND_TEMP_LT to "温度低于",
        COND_TEMP_GT to "温度高于",
        COND_AQI_GT to "AQI 高于",
        COND_AQI_LT to "AQI 低于",
        COND_PM25_GT to "PM2.5 高于",
        COND_SPEED_GT to "车速高于",
        COND_SPEED_LT to "车速低于",
        COND_VOLTAGE_LT to "电瓶电压低于",
        COND_FUEL_LT to "电量低于",
        COND_NIGHT_ON to "进入夜间模式",
        COND_DAY_ON to "进入日间模式",
        COND_IGNITION_OFF to "熄火时",
        COND_LOCK_CAR to "车辆上锁时",
        COND_UNLOCK_CAR to "车辆解锁时",
        COND_DOOR_OPEN to "车门打开时",
        COND_TRUNK_OPEN to "后备箱打开时",
        COND_WINDOW_OPEN to "车窗打开时",
        COND_GEAR_EQ to "挡位为",
        COND_AC_ON to "空调开启时",
        COND_SEAT_HEAT_ON to "主驾座椅加热开启时",
        COND_DRIVE_MODE_EQ to "驾驶模式为",
        COND_TIME_RANGE to "处于时间段",
        COND_WEEKDAY to "日期为",
        COND_DOOR_CLOSE to "车门全关时",
        COND_TRUNK_CLOSE to "后备箱关好时",
        COND_SPEED_ZERO to "车辆静止时",
        COND_CHARGING to "充电中",
        COND_LOCKED to "已锁车状态",
        COND_SOC_GT to "电量高于",
        COND_RANGE_LT to "续航低于",
        COND_SEAT_VENT_ON to "主驾座椅通风开启时",
        COND_AMBIENT_ON to "氛围灯开启时",
        COND_MIRROR_HEAT_ON to "后视镜加热开启时",
        COND_CHILD_LOCK_ON to "儿童锁开启时",
    )

    /** 编辑器动作选项（不含打开应用/链接以外的细分在编辑器里按 chip 展开）。 */
    fun actions(): List<Pair<String, String>> = listOf(
        ACTION_SEAT_HEAT_DRIVER to "主驾座椅加热",
        ACTION_SEAT_HEAT_PASSENGER to "副驾座椅加热",
        ACTION_SEAT_VENT_DRIVER to "主驾座椅通风",
        ACTION_SEAT_VENT_PASSENGER to "副驾座椅通风",
        ACTION_CIRC_INNER to "切换内循环",
        ACTION_CIRC_OUTSIDE to "切换外循环",
        ACTION_HVAC_AC_ON to "开启 A/C",
        ACTION_HVAC_AC_OFF to "关闭 A/C",
        ACTION_HVAC_AUTO_ON to "开启 AUTO",
        ACTION_HVAC_POWER_ON to "打开空调",
        ACTION_HVAC_POWER_OFF to "关闭空调",
        ACTION_SET_TEMP_DRIVER to "设定主驾温度",
        ACTION_CLOSE_WINDOWS to "关闭所有车窗",
        ACTION_OPEN_WINDOWS to "打开所有车窗",
        ACTION_DRIVE_MODE to "切换驾驶模式",
        ACTION_TRUNK_OPEN to "打开后备箱",
        ACTION_TRUNK_CLOSE to "关闭后备箱",
        ACTION_WIFI_ON to "打开 Wi-Fi",
        ACTION_WIFI_OFF to "关闭 Wi-Fi",
        ACTION_BLUETOOTH_ON to "打开蓝牙",
        ACTION_BLUETOOTH_OFF to "关闭蓝牙",
        ACTION_TTS to "语音播报",
        ACTION_APP to "打开应用",
        ACTION_URL to "打开链接",
        ACTION_HOTSPOT_ON to "开启热点",
        ACTION_HOTSPOT_OFF to "关闭热点",
        // —— 2.0.25 新增 ——
        ACTION_PEDESTRIAN_OFF to "关闭行人警示音",
        ACTION_PEDESTRIAN_ON to "开启行人警示音",
        ACTION_CHILD_LOCK_ON to "开启儿童锁",
        ACTION_CHILD_LOCK_OFF to "关闭儿童锁",
        ACTION_WINDOW_LOCK_ON to "锁住车窗",
        ACTION_WINDOW_LOCK_OFF to "解锁车窗",
        ACTION_MIRROR_FOLD to "折叠后视镜",
        ACTION_MIRROR_HEAT_ON to "开启后视镜加热",
        ACTION_MIRROR_HEAT_OFF to "关闭后视镜加热",
        ACTION_WIPER_MAINT to "雨刷维护位",
        ACTION_LIGHT_OFF to "关闭所有灯光",
        ACTION_LIGHT_AUTO to "自动大灯",
        ACTION_LIGHT_LOW_ON to "开启近光灯",
        ACTION_LIGHT_LOW_OFF to "关闭近光灯",
        ACTION_LIGHT_REAR_FOG_ON to "开启后雾灯",
        ACTION_LIGHT_REAR_FOG_OFF to "关闭后雾灯",
        ACTION_SCENE_GUARD to "开启守护模式",
        ACTION_SCENE_REST to "开启小憩模式",
        ACTION_SCENE_CAMPING to "开启露营模式",
        ACTION_SCENE_POWER_SAVE to "开启省电模式",
        ACTION_SCENE_SENTINEL_ON to "开启哨兵模式",
        ACTION_SCENE_SENTINEL_OFF to "关闭哨兵模式",
        ACTION_HVAC_AUTO_OFF to "关闭 AUTO",
        ACTION_HVAC_MAX to "最大制冷",
        ACTION_SET_TEMP_PASSENGER to "设定副驾温度",
        ACTION_SET_FAN to "设定风量",
        ACTION_DEFROST_REAR_ON to "开启后除霜",
        ACTION_DEFROST_REAR_OFF to "关闭后除霜",
        ACTION_DAY_MODE to "切换到白天模式",
        ACTION_NIGHT_MODE to "切换到夜间模式",
        ACTION_BACK_HOME to "回到桌面",
        // —— 2.0.26 新增（增程能量） ——
        ACTION_FORCE_CHARGE_ON to "开启强制保电",
        ACTION_FORCE_CHARGE_OFF to "关闭强制保电",
        ACTION_ENERGY_MODE_FUEL to "切到燃油优先",
        ACTION_ENERGY_MODE_EV to "切到纯电优先",
    )

    /** 挡位条件的可选值。 */
    val GEAR_VALUES = listOf("P", "R", "N", "D")

    /** 驾驶模式条件的可选值（`LeapSpec.MODE_*` → 界面文案）。 */
    val DRIVE_MODE_VALUES: List<Pair<String, String>> = listOf(
        "0" to "舒适",
        "1" to "运动",
        "2" to "自定义",
        "4" to "经济",
        "5" to "极致",
    )

    /** 时间段的默认值。 */
    const val DEFAULT_TIME_RANGE = "07:00-09:00"

    /**
     * 切条件时给 `target` 铺一个合理的初始值。
     *
     * 挡位 / 时间段 / 驾驶模式这三类是「选一个值」，不铺的话任务存下去是空 target，
     * 一启动就被判成永不匹配 —— 用户会以为「设了没用」。
     *
     * 注意**不复用上一个条件的 target**：从「座椅档位 2」切到「挡位为」时，
     * `"2"` 会被当成挡位名，永远匹配不上。所以这里只认本条件的合法值。
     */
    fun defaultChoice(condition: String, current: String): String = when (condition) {
        COND_GEAR_EQ -> if (current.trim().uppercase() in GEAR_VALUES) current.trim().uppercase() else "P"
        COND_DRIVE_MODE_EQ -> if (DRIVE_MODE_VALUES.any { it.first == current.trim() }) current.trim() else "0"
        COND_TIME_RANGE -> if (parseTimeRangeOrNull(current) != null) current.trim() else DEFAULT_TIME_RANGE
        COND_WEEKDAY -> if (current.trim() == "weekend" || current.trim() == "weekday") current.trim() else "weekday"
        else -> current
    }

    /** 时间段格式是否合法（`HH:MM-HH:MM`）。 */
    fun parseTimeRangeOrNull(raw: String): Pair<Int, Int>? {
        val parts = raw.trim().split('-')
        if (parts.size != 2) return null
        val from = parseHhMmOrNull(parts[0]) ?: return null
        val to = parseHhMmOrNull(parts[1]) ?: return null
        return from to to
    }

    private fun parseHhMmOrNull(text: String): Int? {
        val hm = text.trim().split(':')
        if (hm.size != 2) return null
        val h = hm[0].toIntOrNull() ?: return null
        val m = hm[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /** 动作需要用户填/选一个目标值（编辑器据此展开明细区）。 */
    fun actionNeedsChoice(action: String): Boolean = when (action) {
        ACTION_SET_TEMP_DRIVER, ACTION_SET_TEMP_PASSENGER, ACTION_DRIVE_MODE,
        ACTION_SET_FAN, ACTION_TTS -> true
        else -> false
    }

    /** 切动作时给 `target` 铺初始值（同样只认本动作的合法值）。 */
    fun defaultActionTarget(action: String, current: String): String = when (action) {
        ACTION_SET_TEMP_DRIVER -> {
            val v = current.toFloatOrNull()
            if (v != null && v in 16f..32f) {
                if (v % 1f == 0f) v.toInt().toString() else String.format(java.util.Locale.US, "%.1f", v)
            } else {
                "24"
            }
        }
        ACTION_DRIVE_MODE -> if (DRIVE_MODE_VALUES.any { it.first == current.trim() }) current.trim() else "0"
        ACTION_SET_TEMP_PASSENGER -> {
            val v = current.toFloatOrNull()
            if (v != null && v in 16f..32f) {
                if (v % 1f == 0f) v.toInt().toString() else String.format(java.util.Locale.US, "%.1f", v)
            } else "24"
        }
        ACTION_SET_FAN -> current.toIntOrNull()?.takeIf { it in 0..7 }?.toString() ?: "3"
        ACTION_SEAT_HEAT_DRIVER, ACTION_SEAT_HEAT_PASSENGER,
        ACTION_SEAT_VENT_DRIVER, ACTION_SEAT_VENT_PASSENGER,
        -> current.toIntOrNull()?.takeIf { it in 0..3 }?.toString() ?: "2"
        // 播报内容跟上一个动作的 target 毫无关系，必须重新填
        ACTION_TTS -> if (current.toIntOrNull() != null) "" else current
        else -> current
    }

    /**
     * 预置自动任务（设置 → 自动任务 → 「导入预置」）。
     *
     * 第一条是用户点名要的：**开机 45 秒后关闭行人警示音**。
     * 延时给 45 秒而不是 0，是因为车机启动后那套语音/车控服务要过一会儿才就绪，
     * 太早发广播会被丢掉（和「开机自启 5 分钟未连上蓝牙再重扫」同源的经验）。
     */
    fun examplePresets(): List<ScheduledTask> = listOf(
        ScheduledTask(
            id = "preset-pedestrian-off-boot",
            condition = COND_BOOT,
            action = ACTION_PEDESTRIAN_OFF,
            target = "",
            delaySeconds = 45,
            threshold = 0f,
            enabled = false,
            cooldownSeconds = COOLDOWN_POWER_EVENT,
        ),
        ScheduledTask(
            id = "preset-cold-seat-heat",
            condition = COND_TEMP_LT,
            threshold = 10f,
            action = ACTION_SEAT_HEAT_DRIVER,
            target = "2",
            delaySeconds = 0,
            enabled = false,
        ),
        ScheduledTask(
            id = "preset-hot-seat-vent",
            condition = COND_TEMP_GT,
            threshold = 28f,
            action = ACTION_SEAT_VENT_DRIVER,
            target = "2",
            delaySeconds = 0,
            enabled = false,
        ),
        ScheduledTask(
            id = "preset-aqi-inner",
            condition = COND_AQI_GT,
            threshold = 100f,
            action = ACTION_CIRC_INNER,
            target = "",
            delaySeconds = 0,
            enabled = false,
        ),
        ScheduledTask(
            id = "preset-aqi-outside",
            condition = COND_AQI_LT,
            threshold = 50f,
            action = ACTION_CIRC_OUTSIDE,
            target = "",
            delaySeconds = 0,
            enabled = false,
        ),
        ScheduledTask(
            id = "preset-lock-close-windows",
            condition = COND_LOCK_CAR,
            threshold = 0f,
            action = ACTION_CLOSE_WINDOWS,
            target = "",
            delaySeconds = 0,
            enabled = false,
            cooldownSeconds = COOLDOWN_POWER_EVENT,
        ),
    )

    /**
     * 任务列表里的条件说明。
     */
    fun conditionLabel(task: ScheduledTask): String = when (task.condition) {
        COND_BOOT -> if (task.delaySeconds > 0) "开机后 ${task.delaySeconds} 秒" else "开机后立即"
        COND_LAUNCH -> if (task.delaySeconds > 0) "打开桌面后 ${task.delaySeconds} 秒" else "打开桌面后立即"
        COND_TEMP_LT -> "温度 ≤ ${formatThreshold(task.condition, task.threshold)}℃"
        COND_TEMP_GT -> "温度 ≥ ${formatThreshold(task.condition, task.threshold)}℃"
        COND_AQI_GT -> "车内 AQI ≥ ${formatThreshold(task.condition, task.threshold)}"
        COND_AQI_LT -> "车内 AQI ≤ ${formatThreshold(task.condition, task.threshold)}"
        COND_PM25_GT -> "车内 PM2.5 ≥ ${formatThreshold(task.condition, task.threshold)}"
        COND_SPEED_GT -> "车速 ≥ ${formatThreshold(task.condition, task.threshold)} km/h"
        COND_SPEED_LT -> "车速 ≤ ${formatThreshold(task.condition, task.threshold)} km/h"
        COND_VOLTAGE_LT -> "电瓶电压 ≤ ${formatThreshold(task.condition, task.threshold)} V"
        COND_FUEL_LT -> "电量 ≤ ${formatThreshold(task.condition, task.threshold)}%"
        COND_NIGHT_ON -> "进入夜间模式时"
        COND_DAY_ON -> "进入日间模式时"
        COND_IGNITION_OFF -> "车辆熄火时"
        COND_LOCK_CAR -> "车辆上锁时"
        COND_UNLOCK_CAR -> "车辆解锁时"
        COND_DOOR_OPEN -> "车门打开时"
        COND_TRUNK_OPEN -> "后备箱打开时"
        COND_WINDOW_OPEN -> "车窗打开时"
        COND_GEAR_EQ -> "挡位为 ${task.target.ifBlank { "P" }}"
        COND_AC_ON -> "空调开启时"
        COND_SEAT_HEAT_ON -> "主驾座椅加热开启时"
        COND_DRIVE_MODE_EQ -> "驾驶模式为 ${driveModeLabel(task.target)}"
        COND_TIME_RANGE -> "处于 ${task.target.ifBlank { DEFAULT_TIME_RANGE }}"
        COND_WEEKDAY -> if (task.target.trim() == "weekend") "周末" else "工作日"
        COND_DOOR_CLOSE -> "车门全关时"
        COND_TRUNK_CLOSE -> "后备箱关好时"
        COND_SPEED_ZERO -> "车辆静止时"
        COND_CHARGING -> "充电中"
        COND_LOCKED -> "已锁车状态"
        COND_SOC_GT -> "电量 ≥ ${formatThreshold(task.condition, task.threshold)}%"
        COND_RANGE_LT -> "续航 ≤ ${formatThreshold(task.condition, task.threshold)} km"
        COND_SEAT_VENT_ON -> "主驾座椅通风开启时"
        COND_AMBIENT_ON -> "氛围灯开启时"
        COND_MIRROR_HEAT_ON -> "后视镜加热开启时"
        COND_CHILD_LOCK_ON -> "儿童锁开启时"
        else -> "打开桌面后"
    }

    /** 驾驶模式 target → 文案。 */
    fun driveModeLabel(target: String): String =
        DRIVE_MODE_VALUES.firstOrNull { it.first == target }?.second ?: (target.ifBlank { "0" })

    /**
     * 任务动作说明。
     */
    fun actionLabel(task: ScheduledTask, appLabel: String? = null): String {
        val level = task.target.toIntOrNull()?.coerceIn(0, 3) ?: 2
        val levelText = if (level == 0) "关闭" else "${level}档"
        return when (task.action) {
            ACTION_URL -> if (task.target.isEmpty()) "打开链接" else task.target
            ACTION_HOTSPOT_ON -> "开启热点"
            ACTION_HOTSPOT_OFF -> "关闭热点"
            ACTION_SEAT_HEAT_DRIVER -> "主驾座椅加热 $levelText"
            ACTION_SEAT_HEAT_PASSENGER -> "副驾座椅加热 $levelText"
            ACTION_SEAT_VENT_DRIVER -> "主驾座椅通风 $levelText"
            ACTION_SEAT_VENT_PASSENGER -> "副驾座椅通风 $levelText"
            ACTION_CIRC_INNER -> "切换为内循环"
            ACTION_CIRC_OUTSIDE -> "切换为外循环"
            ACTION_HVAC_AC_ON -> "开启空调 A/C"
            ACTION_HVAC_AC_OFF -> "关闭空调 A/C"
            ACTION_HVAC_AUTO_ON -> "开启空调 AUTO"
            ACTION_HVAC_POWER_ON -> "打开空调"
            ACTION_HVAC_POWER_OFF -> "关闭空调"
            ACTION_SET_TEMP_DRIVER -> "主驾温度设为 ${formatTempTarget(task.target)}℃"
            ACTION_AMBIENT_ON -> "开启氛围灯"
            ACTION_AMBIENT_OFF -> "关闭氛围灯"
            ACTION_CLOSE_WINDOWS -> "关闭所有车窗"
            ACTION_OPEN_WINDOWS -> "打开所有车窗"
            ACTION_DRIVE_MODE -> "切到${driveModeLabel(task.target)}模式"
            ACTION_TRUNK_OPEN -> "打开后备箱"
            ACTION_TRUNK_CLOSE -> "关闭后备箱"
            ACTION_WIFI_ON -> "打开 Wi-Fi"
            ACTION_WIFI_OFF -> "关闭 Wi-Fi"
            ACTION_BLUETOOTH_ON -> "打开蓝牙"
            ACTION_BLUETOOTH_OFF -> "关闭蓝牙"
            ACTION_TTS -> if (task.target.isBlank()) "语音播报" else "播报「${task.target}」"
            ACTION_PEDESTRIAN_OFF -> "关闭行人警示音"
            ACTION_PEDESTRIAN_ON -> "开启行人警示音"
            ACTION_CHILD_LOCK_ON -> "开启儿童锁"
            ACTION_CHILD_LOCK_OFF -> "关闭儿童锁"
            ACTION_WINDOW_LOCK_ON -> "锁住车窗"
            ACTION_WINDOW_LOCK_OFF -> "解锁车窗"
            ACTION_MIRROR_FOLD -> "折叠后视镜"
            ACTION_MIRROR_HEAT_ON -> "开启后视镜加热"
            ACTION_MIRROR_HEAT_OFF -> "关闭后视镜加热"
            ACTION_WIPER_MAINT -> "进入雨刷维护位"
            ACTION_LIGHT_OFF -> "关闭所有灯光"
            ACTION_LIGHT_AUTO -> "切到自动大灯"
            ACTION_LIGHT_LOW_ON -> "开启近光灯"
            ACTION_LIGHT_LOW_OFF -> "关闭近光灯"
            ACTION_LIGHT_REAR_FOG_ON -> "开启后雾灯"
            ACTION_LIGHT_REAR_FOG_OFF -> "关闭后雾灯"
            ACTION_SCENE_GUARD -> "开启守护模式"
            ACTION_SCENE_REST -> "开启小憩模式"
            ACTION_SCENE_CAMPING -> "开启露营模式"
            ACTION_SCENE_POWER_SAVE -> "开启省电模式"
            ACTION_SCENE_SENTINEL_ON -> "开启哨兵模式"
            ACTION_SCENE_SENTINEL_OFF -> "关闭哨兵模式"
            ACTION_HVAC_AUTO_OFF -> "关闭空调 AUTO"
            ACTION_HVAC_MAX -> "最大制冷"
            ACTION_SET_TEMP_PASSENGER -> "副驾温度设为 ${formatTempTarget(task.target)}℃"
            ACTION_SET_FAN -> "风量设为 ${task.target.toIntOrNull()?.coerceIn(0, 7) ?: 3} 档"
            ACTION_DEFROST_REAR_ON -> "开启后除霜"
            ACTION_DEFROST_REAR_OFF -> "关闭后除霜"
            ACTION_DAY_MODE -> "切换到白天模式"
            ACTION_NIGHT_MODE -> "切换到夜间模式"
            ACTION_BACK_HOME -> "回到桌面"
            else -> if (task.target.isEmpty()) "打开应用" else "打开 ${appLabel ?: task.target}"
        }
    }

    /** 温度 target 的展示（`24` → `24`，`24.5` → `24.5`）。 */
    fun formatTempTarget(target: String): String {
        val v = target.toFloatOrNull() ?: return target
        return if (v % 1f == 0f) v.toInt().toString() else String.format(java.util.Locale.US, "%.1f", v)
    }

    // ------------------------------------------------------------------ 持久化

    /** 任务列表 → JSON 数组字符串。 */
    fun encode(list: List<ScheduledTask>): String = JsonLite.write(list.map { it.toJson() })

    /** JSON 数组字符串 → 任务列表；旧版竖线文本自动回落解析。 */
    fun decode(raw: String): List<ScheduledTask> {
        if (raw.isBlank()) return emptyList()
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            // 排障场景：计划任务 JSON 损坏 —— 解析失败必须留 WARN，否则任务会「凭空消失」
            if (JsonLite.parse(trimmed) == null) {
                Logx.w(LogTags.TASK, "任务 JSON 解析失败", "rawLen" to trimmed.length, "raw" to trimmed.take(200))
                return emptyList()
            }
            val list = JsonLite.parseArray(trimmed).mapNotNull { fromJson(it) }
            if (list.isEmpty()) {
                Logx.w(LogTags.TASK, "任务 JSON 解析后没有可用条目", "rawLen" to trimmed.length)
            }
            return list
        }
        // 旧版竖线文本格式（0.x 的老数据）
        Logx.i(LogTags.TASK, "任务 JSON：命中旧版竖线文本格式，按兼容解析")
        return decodeLegacy(trimmed)
    }

    /** 单个任务 JSON → 任务对象。 */
    fun fromJson(map: Map<String, Any?>?): ScheduledTask? {
        if (map == null) return null
        val id = JsonLite.str(map, "id", "")
        if (id.isBlank()) {
            // 排障场景：任务条目没有 id —— 这条永远不会被调度，会被丢掉
            Logx.w(LogTags.TASK, "任务条目缺少 id，已跳过", "entry" to map.toString().take(200))
            return null
        }
        var condition = JsonLite.str(map, "condition", COND_LAUNCH)
        if (condition == "DELAY") condition = COND_LAUNCH
        if (condition !in KNOWN_CONDITIONS) condition = COND_LAUNCH
        val threshold = (map["threshold"] as? Number)?.toFloat() ?: defaultThreshold(condition)
        val cooldown = JsonLite.int(map, "cooldownSeconds", COOLDOWN_DEFAULT).coerceAtLeast(0)
        return ScheduledTask(
            id = id,
            condition = condition,
            action = JsonLite.str(map, "action", ACTION_APP).ifBlank { ACTION_APP },
            target = JsonLite.str(map, "target", ""),
            delaySeconds = JsonLite.int(map, "delaySeconds", 0).coerceIn(0, DELAY_MAX),
            enabled = JsonLite.bool(map, "enabled", true),
            threshold = threshold,
            cooldownSeconds = cooldown,
            // 旧任务没有这个字段 → 默认只执行一次，行为不变。
            repeatCount = JsonLite.int(map, "repeatCount", REPEAT_ONCE)
                .coerceIn(REPEAT_INFINITE, REPEAT_MAX),
        )
    }

    fun load(prefs: Prefs): MutableList<ScheduledTask> = decode(prefs.stringValue(KEY, "")).toMutableList()

    fun save(prefs: Prefs, tasks: List<ScheduledTask>) {
        prefs.setStringValue(KEY, encode(tasks))
        // 排障场景：任务列表保存了多少条（新建/删除后对不上时看这条）
        Logx.i(LogTags.TASK, "任务列表已保存", "count" to tasks.size)
    }

    fun newId(now: Long = System.currentTimeMillis()): String = "t$now"

    /**
     * 首次启动时把 [examplePresets] 里还没有的任务**自动加进去**（只做一次）。
     *
     * 用户不用跑去点「导入预置」就能看到「开机 45 秒关行人警示音」这条；
     * 播种过之后再删掉，不会在下次启动时又冒出来。
     */
    fun seedPresetsOnce(prefs: Prefs) {
        if (prefs.flag(KEY_PRESETS_SEEDED, false)) return
        prefs.setFlag(KEY_PRESETS_SEEDED, true)
        val tasks = load(prefs)
        val ids = tasks.map { it.id }.toSet()
        val added = examplePresets().filter { it.id !in ids }
        if (added.isEmpty()) return
        save(prefs, tasks + added)
        Logx.i(LogTags.TASK, "预置任务已播种", "count" to added.size)
    }

    // ------------------------------------------------------------------ 开机自动热点

    fun isHotspotAutoEnabled(prefs: Prefs): Boolean = prefs.flag(KEY_HOTSPOT_AUTO, false)

    fun setHotspotAutoEnabled(prefs: Prefs, enabled: Boolean) {
        val from = isHotspotAutoEnabled(prefs)
        prefs.setFlag(KEY_HOTSPOT_AUTO, enabled)
        // 排障场景：开机自动热点开关改了没生效
        Logx.i(
            LogTags.TASK,
            "设置变更",
            "key" to KEY_HOTSPOT_AUTO,
            "name" to "自动热点",
            "from" to from,
            "to" to enabled,
        )
    }

    // ------------------------------------------------------------------ 旧格式兜底

    private fun decodeLegacy(raw: String): List<ScheduledTask> =
        raw.split('\n').filter { it.isNotBlank() }.mapNotNull { ScheduledTask.decode(it) }

    fun esc(s: String): String = s.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A")

    fun unesc(s: String): String = s.replace("%7C", "|").replace("%0A", "\n").replace("%25", "%")
}
