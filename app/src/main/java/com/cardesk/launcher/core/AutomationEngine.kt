package com.cardesk.launcher.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo

/**
 * 自动任务条件引擎：按车辆传感器/状态快照评估规则，边沿触发 + 冷却防抖后执行对应车控或系统动作。
 */
object AutomationEngine {

    /** 用于条件评估的实时传感器/状态快照。 */
    data class Snapshot(
        val tempC: Float? = null,
        val aqiIndoor: Int? = null,
        val pm25Indoor: Int? = null,
        val speedKmh: Int? = null,
        val batteryVoltage: Float? = null,
        val isNight: Boolean? = null,
        val ignitionState: Int? = null,

        // —— 2.0.23：车身/座舱条件用的字段（都来自 `VehicleInfo` 与空调状态，不额外读车）——

        /** 任一车门开着；读不到为 null。 */
        val doorOpen: Boolean? = null,
        /** 后备箱开着；读不到为 null。 */
        val trunkOpen: Boolean? = null,
        /** 任一一扇车窗开着；读不到为 null。 */
        val windowOpen: Boolean? = null,
        /** 挡位（`P`/`R`/`N`/`D`）；读不到为 null。 */
        val gear: String? = null,
        /** 空调是否在运行（总电源或 A/C 任一为真）。 */
        val acOn: Boolean? = null,
        /** 主驾座椅加热档位（0 = 关）。 */
        val seatHeatDriver: Int? = null,
        /** 驾驶模式原始值（`DriveMode.SELECTION_*`）。 */
        val driveModeRaw: Int? = null,
        /** 电量/油量百分比（0..100）。 */
        val fuelPercent: Int? = null,
        /** 当前时刻的「当天第几分钟」（0..1439），时间段条件用。 */
        val minuteOfDay: Int? = null,

        // —— 2.0.25：新增条件用的字段 ——

        /** 剩余续航（km）。 */
        val rangeKm: Int? = null,
        /** 动力电池电量（SOC，%）；增程版才有独立值。 */
        val socPercent: Int? = null,
        /** 主驾座椅通风档位（0 = 关）。 */
        val seatVentDriver: Int? = null,
        /** 是否在充电。 */
        val charging: Boolean? = null,
        /** 车辆是否处于锁车状态（静态值，不是边沿）。 */
        val locked: Boolean? = null,
        /** 星期（1 = 周一 … 7 = 周日）。 */
        val dayOfWeek: Int? = null,
        val speedFenceAt: Long = 0L,
    )

    private val lastMatched = HashMap<String, Boolean>()
    private val motionGaps = HashSet<String>()
    private val speedFences = HashMap<String, Long>()
    private fun speedCondition(condition: String): Boolean = condition in setOf(
        ScheduledTasks.COND_SPEED_GT, ScheduledTasks.COND_SPEED_LT, ScheduledTasks.COND_SPEED_ZERO)
    private fun motionCondition(condition: String): Boolean = condition in setOf(
        ScheduledTasks.COND_GEAR_EQ, ScheduledTasks.COND_SPEED_GT, ScheduledTasks.COND_SPEED_LT, ScheduledTasks.COND_SPEED_ZERO)

    /** Legacy snapshots are usable only for the still-selected real non-C11 gateway. */
    internal fun legacyMotionAllowed(snapshotC11: Boolean, snapshotSimulated: Boolean, realLegacyGateway: Boolean): Boolean =
        realLegacyGateway && !snapshotC11 && !snapshotSimulated

    internal fun motionFresh(c11: Boolean, observed: Long?, now: Long, key: com.cardesk.launcher.vehicle.signal.SignalKey): Boolean =
        !c11 || (observed != null && observed in 1L..now && now - observed <= key.staleMs)
    private val lastFiredAtMs = HashMap<String, Long>()
    private var lastIgnitionState: Int? = null

    /**
     * 正在循环执行的任务。
     *
     * 触发一次只记一条；后面按 [ScheduledTasks.REPEAT_INTERVAL_MS] 在
     * [tick] 里继续下发，不另开线程。任务被停用/删除、配置变化或
     * 持续条件不再成立时移除。
     */
    private class RepeatJob(
        val task: ScheduledTask,
        var left: Int,
        val infinite: Boolean,
        var nextAtMs: Long,
    )

    private val repeatJobs = HashMap<String, RepeatJob>()

    private fun isPoweredState(state: Int): Boolean =
        state == AdaptapiSensors.IGNITION_ACTIVE || state == AdaptapiSensors.IGNITION_DRIVING

    private fun isIgnitionOffTarget(state: Int): Boolean =
        state == AdaptapiSensors.IGNITION_CONVENIENCE ||
            state == AdaptapiSensors.IGNITION_INACTIVE ||
            state == AdaptapiSensors.IGNITION_ABANDON

    /**
     * 熄火跳变判定（仅向下掉电方向，解锁上车的 `ABANDON -> INACTIVE -> CONVENIENCE` 向上方向绝不误触）：
     * - 行驶中/已通电 → 便捷模式 / 已熄火 / 离车；
     * - 便捷模式 → 已熄火（原地通电后彻底熄火）。
     */
    private fun isIgnitionOffTransition(prev: Int, curr: Int): Boolean =
        (isPoweredState(prev) && isIgnitionOffTarget(curr)) ||
            (prev == AdaptapiSensors.IGNITION_CONVENIENCE && curr == AdaptapiSensors.IGNITION_INACTIVE)

    fun fromVehicle(info: VehicleInfo, weatherTempC: Int?, isNight: Boolean?): Snapshot {
        val temp = info.ambientTemp.takeIf { !it.isNaN() } ?: weatherTempC?.toFloat()
        val hvac = runCatching { VehicleController.state }.getOrNull()
        val now = System.currentTimeMillis()
        // A previously built UI snapshot cannot authorize work after the live gateway vetoed
        // its motion evidence (even before its nominal TTL expires).
        val gateway = runCatching { VehicleController.gateway }.getOrNull()
        val liveLeap = gateway as? com.cardesk.launcher.vehicle.leap.LeapmotorGateway
        val c11 = liveLeap != null || info.c11MotionEvidence
        val liveMotion = liveLeap?.takeIf { it.isConnected() && !info.simulated }?.state
        val speedSample = liveMotion?.freshObservation(com.cardesk.launcher.vehicle.signal.SignalKey.SPEED_KMH, now)
        val gearSample = liveMotion?.freshObservation(com.cardesk.launcher.vehicle.signal.SignalKey.GEAR, now)
        val legacy = legacyMotionAllowed(info.c11MotionEvidence, info.simulated,
            gateway != null && liveLeap == null && gateway !is com.cardesk.launcher.vehicle.MockVehicleGateway)
        val speed = if (c11) (speedSample?.value as? Number)?.toInt() else info.speedKmh.takeIf { legacy }
        val gear = if (c11) gearSample?.value as? String else info.gear.takeIf { legacy }
        return Snapshot(
            tempC = temp,
            aqiIndoor = info.aqiIndoor,
            pm25Indoor = info.pm25Indoor,
            speedKmh = speed?.takeIf { it >= 0 &&
                motionFresh(c11, speedSample?.timestampMs, now, com.cardesk.launcher.vehicle.signal.SignalKey.SPEED_KMH) },
            batteryVoltage = info.batteryVoltage,
            isNight = isNight,
            ignitionState = info.ignitionState,
            doorOpen = info.doorsClosed?.any { it == false },
            trunkOpen = info.trunkClosed?.let { !it },
            windowOpen = info.windowsOpen?.any { it },
            gear = gear?.takeIf { it in setOf("P", "R", "N", "D") &&
                motionFresh(c11, gearSample?.timestampMs, now, com.cardesk.launcher.vehicle.signal.SignalKey.GEAR) },
            acOn = hvac?.let { it.power || it.ac },
            seatHeatDriver = hvac?.seatHeatDriver,
            driveModeRaw = info.driveModeRaw,
            fuelPercent = info.fuelPercent,
            minuteOfDay = minuteOfDay(System.currentTimeMillis()),
            rangeKm = info.rangeKm.takeIf { it > 0 },
            socPercent = info.socPercent,
            seatVentDriver = hvac?.seatVentDriver,
            charging = leapState()?.charging,
            locked = leapState()?.locked,
            dayOfWeek = dayOfWeek(System.currentTimeMillis()),
            speedFenceAt = liveMotion?.let { maxOf(it.speedVetoAt, it.motionGapAt) } ?: 0L,
        )
    }

    /** 零跑网关的实时解析状态（其它车机上为 null，对应条件就不成立）。 */
    private fun leapState(): com.cardesk.launcher.vehicle.leap.LeapState? = runCatching {
        (com.cardesk.launcher.vehicle.VehicleController.gateway as? com.cardesk.launcher.vehicle.leap.LeapmotorGateway)?.state
    }.getOrNull()

    /** 毫秒时间戳 → 星期（1 = 周一 … 7 = 周日）。 */
    fun dayOfWeek(nowMs: Long): Int {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = nowMs
        // Calendar.SUNDAY = 1 … SATURDAY = 7；换算成 ISO（周一 = 1）
        return if (cal.get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.SUNDAY) {
            7
        } else {
            cal.get(java.util.Calendar.DAY_OF_WEEK) - 1
        }
    }

    /**
     * 毫秒时间戳 → 「当天第几分钟」（0..1439）。
     *
     * 用系统时区的墙上时间，不用 UTC —— 时间段条件是给人看的。
     */
    fun minuteOfDay(nowMs: Long): Int {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = nowMs
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    }

    /**
     * 「`HH:MM-HH:MM`」时间段解析成 起/止 两个分钟数；格式不对返回 null（条件不成立，不误触发）。
     *
     * 解析实现与编辑器共用 [ScheduledTasks.parseTimeRangeOrNull]，避免两处口径不一致。
     */
    fun parseTimeRange(raw: String): Pair<Int, Int>? = ScheduledTasks.parseTimeRangeOrNull(raw)

    /** 某个分钟数是否落在 [from, to) 区间内（`from > to` 视为跨零点）。 */
    fun inTimeRange(now: Int, from: Int, to: Int): Boolean =
        if (from <= to) now in from until to else now >= from || now < to

    /**
     * AdaptAPI 的驾驶模式值 → 车友广播通道的档位号（`LeapSpec.MODE_*`）。
     *
     * 两套编号完全不同：AdaptAPI 是 `57049113x` 系列，广播通道是 `0/1/2/4/5`。
     * 自动任务里用户选的是后者（和车机语音一致），所以这里做一次翻译；
     * 认不出来的模式（越野/雪地…）返回 -1，条件判为不匹配。
     */
    fun leapModeOf(raw: Int?): Int {
        val v = raw ?: return -1
        return when (v) {
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_COMFORT,
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_COMFORT_HEV,
            -> com.cardesk.launcher.vehicle.leap.LeapSpec.MODE_COMFORT
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_SPORT ->
                com.cardesk.launcher.vehicle.leap.LeapSpec.MODE_SPORT
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_CUSTOM ->
                com.cardesk.launcher.vehicle.leap.LeapSpec.MODE_CUSTOM
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO,
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO_PHEV,
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO_PLUS,
            -> com.cardesk.launcher.vehicle.leap.LeapSpec.MODE_ECO
            // 车机里没有独立的「领跑」AdaptAPI 值：动力/赛道都算极致档
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_POWER,
            com.cardesk.launcher.vehicle.DriveMode.SELECTION_TRACK,
            -> com.cardesk.launcher.vehicle.leap.LeapSpec.MODE_EXTREME
            else -> -1
        }
    }

    /**
     * 上锁 / 解锁条件的「电平」判定：返回当前是不是「已上锁」（或已解锁）。
     *
     * 真正的边沿（false → true）交给 [evaluate] 的 `lastMatched` 处理，
     * 这里只回答此刻的状态，避免在条件函数里各自记一份历史。
     *
     * 取值优先级：
     * 1. `LeapState.locked`（`9144 BCM_VEHLOCKSTS` / XML `carLock`）—— 实车准；
     * 2. 读不到锁信号时：上锁退回点火「离车（ABANDON）」，解锁退回「点火不在离车」，
     *    兼容只上报点火状态的老固件；两者都不是时返回 null，不误触发。
     */
    private fun lockLevel(s: Snapshot, wantLocked: Boolean): Boolean? {
        s.locked?.let { return it == wantLocked }
        val ign = s.ignitionState
        if (ign == null || ign == AdaptapiSensors.IGNITION_UNKNOWN) return null
        return if (wantLocked) {
            ign == AdaptapiSensors.IGNITION_ABANDON
        } else {
            ign != AdaptapiSensors.IGNITION_ABANDON
        }
    }

    /** 评估单条条件是否满足；传感器数据不可用时返回 null（不改变状态、不误触发）。 */
    fun matches(task: ScheduledTask, s: Snapshot): Boolean? = when (task.condition) {
        ScheduledTasks.COND_TEMP_LT -> s.tempC?.let { it <= task.threshold }
        ScheduledTasks.COND_TEMP_GT -> s.tempC?.let { it >= task.threshold }
        ScheduledTasks.COND_AQI_GT -> s.aqiIndoor?.let { it >= task.threshold }
        ScheduledTasks.COND_AQI_LT -> s.aqiIndoor?.let { it <= task.threshold }
        ScheduledTasks.COND_PM25_GT -> s.pm25Indoor?.let { it >= task.threshold }
        ScheduledTasks.COND_SPEED_GT -> s.speedKmh?.takeIf { it >= 0 }?.let { it >= task.threshold }
        ScheduledTasks.COND_VOLTAGE_LT -> s.batteryVoltage?.let { it <= task.threshold }
        ScheduledTasks.COND_NIGHT_ON -> s.isNight?.let { it }
        ScheduledTasks.COND_DAY_ON -> s.isNight?.let { !it }
        ScheduledTasks.COND_IGNITION_OFF -> {
            val curr = s.ignitionState
            if (curr == null || curr == AdaptapiSensors.IGNITION_UNKNOWN) {
                null
            } else {
                val prev = lastIgnitionState
                prev != null && isIgnitionOffTransition(prev, curr)
            }
        }
        // 锁车：以真实锁信号（9144 / carLock）为准，只有这一下才触发；
        // 锁信号缺失时退回点火「离车」，兼容只发点火事件的老固件。
        ScheduledTasks.COND_LOCK_CAR -> lockLevel(s, wantLocked = true)
        ScheduledTasks.COND_UNLOCK_CAR -> lockLevel(s, wantLocked = false)

        // —— 2.0.23 新车身/座舱条件 ——

        ScheduledTasks.COND_DOOR_OPEN -> s.doorOpen
        ScheduledTasks.COND_TRUNK_OPEN -> s.trunkOpen
        ScheduledTasks.COND_WINDOW_OPEN -> s.windowOpen
        ScheduledTasks.COND_GEAR_EQ -> {
            val want = task.target.trim().uppercase().ifBlank { "P" }
            s.gear?.takeIf { it in setOf("P", "R", "N", "D") }?.let { it == want }
        }
        ScheduledTasks.COND_SPEED_LT -> s.speedKmh?.takeIf { it >= 0 }?.let { it <= task.threshold }
        ScheduledTasks.COND_FUEL_LT -> s.fuelPercent?.let { it <= task.threshold }
        ScheduledTasks.COND_AC_ON -> s.acOn
        ScheduledTasks.COND_SEAT_HEAT_ON -> s.seatHeatDriver?.let { it > 0 }
        ScheduledTasks.COND_DRIVE_MODE_EQ -> {
            val cur = leapModeOf(s.driveModeRaw)
            if (cur < 0) {
                null
            } else {
                cur == (task.target.toIntOrNull() ?: 0)
            }
        }
        ScheduledTasks.COND_TIME_RANGE -> {
            val now = s.minuteOfDay
            val range = parseTimeRange(task.target.ifBlank { ScheduledTasks.DEFAULT_TIME_RANGE })
            if (now == null || range == null) null else inTimeRange(now, range.first, range.second)
        }

        // —— 2.0.25 新条件 ——

        ScheduledTasks.COND_DOOR_CLOSE -> s.doorOpen?.let { !it }
        ScheduledTasks.COND_TRUNK_CLOSE -> s.trunkOpen?.let { !it }
        ScheduledTasks.COND_SPEED_ZERO -> s.speedKmh?.takeIf { it >= 0 }?.let { it <= 1 }
        ScheduledTasks.COND_CHARGING -> s.charging
        ScheduledTasks.COND_LOCKED -> s.locked
        ScheduledTasks.COND_SOC_GT -> s.socPercent?.let { it >= task.threshold }
        ScheduledTasks.COND_RANGE_LT -> s.rangeKm?.let { it <= task.threshold }
        ScheduledTasks.COND_SEAT_VENT_ON -> s.seatVentDriver?.let { it > 0 }
        ScheduledTasks.COND_AMBIENT_ON ->
            com.cardesk.launcher.vehicle.leap.LeapStates.ambientOn()
        ScheduledTasks.COND_MIRROR_HEAT_ON ->
            com.cardesk.launcher.vehicle.leap.LeapStates.mirrorHeat()
        ScheduledTasks.COND_CHILD_LOCK_ON ->
            com.cardesk.launcher.vehicle.leap.LeapStates.childLock()
        ScheduledTasks.COND_WEEKDAY -> {
            val d = s.dayOfWeek
            if (d == null) {
                null
            } else {
                val wantWeekend = task.target.trim() != "weekday"
                val isWeekend = d >= 6
                isWeekend == wantWeekend
            }
        }
        else -> null
    }

    /** 评估本轮应触发的任务列表（边沿触发 `false -> true` 且满足冷却时间；线程安全）。 */
    @Synchronized
    fun evaluate(tasks: List<ScheduledTask>, snapshot: Snapshot, nowMs: Long): List<ScheduledTask> {
        val triggered = mutableListOf<ScheduledTask>()
        for (task in tasks) {
            if (!task.enabled || !ScheduledTasks.isAutomaticActionAllowed(task.action) || ScheduledTasks.isStartupCondition(task.condition)) continue
            if (speedCondition(task.condition)) {
                val previous = speedFences.put(task.id, snapshot.speedFenceAt)
                if (previous != null && previous != snapshot.speedFenceAt ||
                    previous == null && snapshot.speedFenceAt > 0L) motionGaps.add(task.id)
            }
            val matched = matches(task, snapshot)
            if (matched == null) {
                if (motionCondition(task.condition)) motionGaps.add(task.id)
                continue
            }
            // A sampling gap cannot prove an edge. The first known value after it
            // only establishes a new baseline; continued/queued repeats are not resumed.
            if (motionGaps.remove(task.id)) {
                lastMatched[task.id] = matched
                continue
            }
            if (!matched) {
                lastMatched[task.id] = false
                continue
            }
            // 已经处于「条件成立」状态：等它先回到不成立才会再触发。
            if (lastMatched[task.id] == true) continue

            // 上锁 / 解锁只认「这一下」的边沿：首帧只建立基线。
            // 否则冷启动时车已经锁着，会立刻补一次「上锁」把童锁再开一遍。
            if (!lastMatched.containsKey(task.id) && ScheduledTasks.isLockEdgeCondition(task.condition)) {
                lastMatched[task.id] = true
                continue
            }

            val lastAt = lastFiredAtMs[task.id] ?: Long.MIN_VALUE
            // 挡位是每次换挡一个独立事件，不做冷却；其它条件保留防抖。
            val cooldownMs = if (task.condition == ScheduledTasks.COND_GEAR_EQ) {
                0L
            } else {
                task.cooldownSeconds.coerceAtLeast(0) * 1000L
            }
            if (lastAt == Long.MIN_VALUE || nowMs - lastAt >= cooldownMs) {
                lastMatched[task.id] = true
                lastFiredAtMs[task.id] = nowMs
                triggered += task
            }
            // 被冷却挡住时**不要**把 lastMatched 标成 true：
            // 否则条件一直成立，这一轮边沿就被永久吞掉了（D→N→D 只动一次的老问题）。
        }
        val currIgn = snapshot.ignitionState
        if (currIgn != null && currIgn != AdaptapiSensors.IGNITION_UNKNOWN) {
            lastIgnitionState = currIgn
        }
        return triggered
    }

    @Synchronized
    fun resetState() {
        lastMatched.clear()
        motionGaps.clear()
        speedFences.clear()
        lastFiredAtMs.clear()
        lastIgnitionState = null
        repeatJobs.clear()
    }

    /** 停掉某条任务的循环（停用、删除、改配置时调用）。 */
    @Synchronized
    fun cancelRepeat(taskId: String) {
        repeatJobs.remove(taskId)
    }

    /**
     * 清掉一条任务的边沿/冷却状态（编辑保存、重新启用、删除时调用）。
     *
     * 不这样做的话：条件一直成立时编辑任务，`lastMatched` 仍是 true，
     * 新配置要等条件先断开一次才会生效，看起来像「改了没用」。
     */
    @Synchronized
    fun resetTask(taskId: String) {
        lastMatched.remove(taskId)
        motionGaps.remove(taskId)
        speedFences.remove(taskId)
        lastFiredAtMs.remove(taskId)
        repeatJobs.remove(taskId)
    }

    @Synchronized
    fun tick(context: Context, prefs: Prefs, snapshot: Snapshot) {
        val tasks = ScheduledTasks.load(prefs)
        val now = SystemClock.elapsedRealtime()
        // 先补发到点的循环，再处理这一轮新的条件边沿。
        runDueRepeats(context, tasks, snapshot, now)
        val fired = evaluate(tasks, snapshot, now)
        for (task in fired) {
            Logx.i(
                LogTags.TASK,
                "自动任务条件触发",
                "id" to task.id,
                "condition" to task.condition,
                "threshold" to task.threshold,
                "action" to task.action,
                "target" to task.target,
                "repeatCount" to task.repeatCount,
            )
            executeActionSafely(context, task)
            startRepeat(task, now)
        }
    }

    /** 执行动作并统一记异常（自动触发和循环补发共用）。 */
    private fun executeActionSafely(context: Context, task: ScheduledTask) {
        runCatching { executeAction(context, task) }.onFailure {
            Logx.e(LogTags.TASK, "自动任务执行异常", it, "id" to task.id, "action" to task.action)
        }
    }

    /**
     * 开始一条任务的循环（首个动作已经由 [tick] 立即执行）。
     *
     * `repeatCount = 1` 什么都不排；`0` 无限；`N` 再补 N-1 次。
     * 同一条任务重复触发时直接覆盖旧循环，不会叠加两条。
     */
    @Synchronized
    private fun startRepeat(task: ScheduledTask, nowMs: Long) {
        val count = task.repeatCount.coerceIn(
            ScheduledTasks.REPEAT_INFINITE,
            ScheduledTasks.REPEAT_MAX,
        )
        if (count == ScheduledTasks.REPEAT_ONCE) {
            repeatJobs.remove(task.id)
            return
        }
        repeatJobs[task.id] = RepeatJob(
            task = task,
            left = if (count == ScheduledTasks.REPEAT_INFINITE) 0 else count - 1,
            infinite = count == ScheduledTasks.REPEAT_INFINITE,
            nextAtMs = nowMs + ScheduledTasks.REPEAT_INTERVAL_MS,
        )
    }

    /**
     * 到点补发循环动作。
     *
     * - 任务被删除 / 停用 / 动作或循环次数改了 → 停；
     * - 持续条件（挡位、温度、门开关…）不再成立 → 停；
     * - 边沿条件（熄火、锁车）没有「现在仍成立」的语义，只能靠停用任务停。
     */
    @Synchronized
    private fun runDueRepeats(
        context: Context,
        tasks: List<ScheduledTask>,
        snapshot: Snapshot,
        nowMs: Long,
    ) {
        if (repeatJobs.isEmpty()) return
        val byId = tasks.associateBy { it.id }
        val iterator = repeatJobs.entries.iterator()
        while (iterator.hasNext()) {
            val (id, job) = iterator.next()
            val current = byId[id]
            if (current == null || !current.enabled) {
                iterator.remove()
                continue
            }
            if (current.action != job.task.action ||
                current.target != job.task.target ||
                current.repeatCount != job.task.repeatCount
            ) {
                iterator.remove()
                continue
            }
            // A hidden veto/recovery between ticks cannot renew an in-flight speed repeat.
            if (speedCondition(current.condition) && speedFences[id] != snapshot.speedFenceAt) {
                iterator.remove()
                continue
            }
            if (ScheduledTasks.isLevelCondition(current.condition)) {
                val still = matches(current, snapshot)
                // 只有「明确仍成立」才继续；条件不成立或这一帧读不到都停，
                // 避免传感器丢失时无限循环一直往车里发命令。
                if (still != true) {
                    Logx.i(
                        LogTags.TASK,
                        "循环停止：条件不再成立",
                        "id" to id,
                        "condition" to current.condition,
                        "matched" to still,
                    )
                    iterator.remove()
                    continue
                }
            }
            if (nowMs < job.nextAtMs) continue

            Logx.d(
                LogTags.TASK,
                "自动任务循环执行",
                "id" to id,
                "action" to current.action,
                "left" to if (job.infinite) "infinite" else job.left,
            )
            executeActionSafely(context, current)
            if (job.infinite) {
                job.nextAtMs = nowMs + ScheduledTasks.REPEAT_INTERVAL_MS
            } else {
                job.left -= 1
                if (job.left > 0) {
                    job.nextAtMs = nowMs + ScheduledTasks.REPEAT_INTERVAL_MS
                } else {
                    iterator.remove()
                }
            }
        }
    }

    /** 记录一条车控动作的结果（统一日志口径，排障时一眼能看出是哪条动作没生效）。 */
    private fun logAct(task: ScheduledTask, what: String, ok: Boolean) {
        Logx.i(LogTags.TASK, "自动任务车控", "id" to task.id, "what" to what, "ok" to ok)
        // 手动测试时把回执顺手收进结果里（自动触发时这里没有 sink，什么都不做）
        testSink.get()?.add(what to ok)
    }

    // ------------------------------------------------------------ 手动测试执行

    /**
     * 手动「测试执行」的结果。
     *
     * 三种状态必须分开，否则用户还是分不清「没发出去」和「发出去了车没动」：
     * - [receipts] 为空：这条动作在我们的通道里**没有回读**（如座椅、空调走广播），
     *   只能算「已下发」，车到底动没动得看车；
     * - 全部 ok：通道给了成功回执；
     * - 有 false：通道明确拒绝（这类才是真故障）。
     */
    data class TestOutcome(
        val action: String,
        val target: String,
        val receipts: List<Pair<String, Boolean>>,
        val error: String? = null,
    ) {
        /** 有明确回执且全部失败，或者抛了异常。 */
        val failed: Boolean
            get() = error != null || receipts.any { !it.second }

        /** 灰度：没有回执 ≠ 失败。 */
        val ok: Boolean get() = !failed

        /** 面板/Toast 用的一行结果。 */
        fun summary(): String {
            val name = if (action == ScheduledTasks.ACTION_APP && target.isNotBlank()) {
                "打开 $target"
            } else {
                ScheduledTasks.actionLabel(
                    ScheduledTask(id = "", condition = "", action = action, target = target),
                )
            }
            if (error != null) return "测试失败：$name · $error"
            if (receipts.isEmpty()) return "已下发：$name（无回读，请看车辆反应）"
            val bad = receipts.filter { !it.second }.map { it.first }
            val good = receipts.filter { it.second }.map { it.first }
            return if (bad.isEmpty()) {
                "测试通过：${good.joinToString("、")}（通道已接受）"
            } else {
                "测试失败：${bad.joinToString("、")} 未被接受"
            }
        }
    }

    /** 当前线程正在做手动测试时，[logAct] 把回执塞到这里。 */
    private val testSink = ThreadLocal<MutableList<Pair<String, Boolean>>?>()

    /**
     * 手动执行一次任务动作（**不看条件、不改任务状态、不写冷却**）。
     *
     * 用途：用户配好一条规则后，想确认「动作这一头通不通」——
     * 条件是否满足要等真实场景，但动作能不能下发当场就能验。
     * 直接复用 [executeAction]，所以测试走的是和自动触发**同一条通道**，
     * 测试成功即代表自动触发时这条动作也能发出去。
     */
    fun testRun(context: Context, task: ScheduledTask): TestOutcome {
        val sink = ArrayList<Pair<String, Boolean>>(4)
        testSink.set(sink)
        var error: String? = null
        try {
            executeAction(context, task)
        } catch (t: Throwable) {
            error = (t.message ?: t.javaClass.simpleName).take(60)
            Logx.e(LogTags.TASK, "手动测试执行异常", t, "id" to task.id, "action" to task.action)
        } finally {
            testSink.set(null)
        }
        val outcome = TestOutcome(task.action, task.target, sink.toList(), error)
        // 排障场景：点了「测试」但没反应 —— 这条日志能看出动作、目标与回执
        Logx.event(
            LogTags.TASK,
            "手动测试执行",
            "id" to task.id,
            "action" to task.action,
            "target" to task.target,
            "ok" to outcome.ok,
            "receipts" to sink.joinToString(",") { "${it.first}=${it.second}" },
            "error" to (error ?: ""),
        )
        return outcome
    }

    /** 执行单条动作（供自动任务引擎与开机/进桌面调度共用）。 */
    fun executeAction(context: Context, task: ScheduledTask) {
        // 执行端拒绝历史配置中的危险自动操作；不修改用户存量任务。
        if (!ScheduledTasks.isAutomaticActionAllowed(task.action)) {
            Logx.w(LogTags.TASK, "自动任务已拒绝：此动作不允许自动执行", "id" to task.id)
            return
        }
        when (task.action) {
            ScheduledTasks.ACTION_SEAT_HEAT_DRIVER -> {
                val lvl = task.target.toIntOrNull()?.coerceIn(0, 3) ?: 2
                VehicleController.setSeatLevel(
                    HvacIds.ZONE_DRIVER, heat = true, level = lvl, deferUntilReady = true,
                )
            }
            ScheduledTasks.ACTION_SEAT_HEAT_PASSENGER -> {
                val lvl = task.target.toIntOrNull()?.coerceIn(0, 3) ?: 2
                VehicleController.setSeatLevel(
                    HvacIds.ZONE_PASSENGER, heat = true, level = lvl, deferUntilReady = true,
                )
            }
            ScheduledTasks.ACTION_SEAT_VENT_DRIVER -> {
                val lvl = task.target.toIntOrNull()?.coerceIn(0, 3) ?: 2
                VehicleController.setSeatLevel(
                    HvacIds.ZONE_DRIVER, heat = false, level = lvl, deferUntilReady = true,
                )
            }
            // —— 2.0.23 新增动作 ——
            ScheduledTasks.ACTION_SEAT_VENT_PASSENGER -> {
                val lvl = task.target.toIntOrNull()?.coerceIn(0, 3) ?: 2
                VehicleController.setSeatLevel(
                    HvacIds.ZONE_PASSENGER, heat = false, level = lvl, deferUntilReady = true,
                )
            }
            ScheduledTasks.ACTION_HVAC_POWER_ON -> hvacPower(true)
            ScheduledTasks.ACTION_HVAC_POWER_OFF -> hvacPower(false)
            ScheduledTasks.ACTION_HVAC_AC_OFF ->
                VehicleController.setAc(false, deferUntilReady = true)
            ScheduledTasks.ACTION_SET_TEMP_DRIVER -> {
                val celsius = task.target.toFloatOrNull()?.coerceIn(16f, 32f) ?: 24f
                val ok = com.cardesk.launcher.vehicle.leap.LeapActuator
                    .setTempC(passenger = false, celsius = celsius)
                Logx.i(LogTags.TASK, "自动任务设定主驾温度", "celsius" to celsius, "ok" to ok)
            }

            ScheduledTasks.ACTION_TRUNK_OPEN ->
                Logx.i(
                    LogTags.TASK, "自动任务开后备箱",
                    "ok" to com.cardesk.launcher.vehicle.leap.LeapActuator.trunk(true),
                )
            ScheduledTasks.ACTION_TRUNK_CLOSE ->
                Logx.i(
                    LogTags.TASK, "自动任务关后备箱",
                    "ok" to com.cardesk.launcher.vehicle.leap.LeapActuator.trunk(false),
                )
            ScheduledTasks.ACTION_WIFI_ON -> com.cardesk.launcher.vehicle.leap.LeapActuator.wifi(true)
            ScheduledTasks.ACTION_WIFI_OFF -> com.cardesk.launcher.vehicle.leap.LeapActuator.wifi(false)
            ScheduledTasks.ACTION_BLUETOOTH_ON ->
                com.cardesk.launcher.vehicle.leap.LeapActuator.bluetooth(true)
            ScheduledTasks.ACTION_BLUETOOTH_OFF ->
                com.cardesk.launcher.vehicle.leap.LeapActuator.bluetooth(false)
            ScheduledTasks.ACTION_TTS -> TtsAnnouncer.speak(context, task.target)
            ScheduledTasks.ACTION_CIRC_INNER ->
                VehicleController.setCirculation(inner = true, deferUntilReady = true)
            ScheduledTasks.ACTION_CIRC_OUTSIDE ->
                VehicleController.setCirculation(inner = false, deferUntilReady = true)
            ScheduledTasks.ACTION_HVAC_AC_ON ->
                VehicleController.setAc(true, deferUntilReady = true)
            ScheduledTasks.ACTION_HVAC_AUTO_ON ->
                VehicleController.setAuto(true, deferUntilReady = true)
            // 氛围灯（原车律动 + 外接高德灯带）整体移除：动作仍保留为空实现，
            // 老用户存过的自动化任务不会因为「未知动作」被静默丢掉。
            ScheduledTasks.ACTION_AMBIENT_ON,
            ScheduledTasks.ACTION_AMBIENT_OFF ->
                Logx.i(LogTags.TASK, "氛围灯已移除，任务跳过", "id" to task.id)
            ScheduledTasks.ACTION_CLOSE_WINDOWS -> {
                OemWindowController.setWindowsClosedAsync(context, closed = true) { ok ->
                    Logx.i(LogTags.TASK, "自动任务关闭所有车窗完成", "id" to task.id, "ok" to ok)
                }
            }
            ScheduledTasks.ACTION_OPEN_WINDOWS -> {
                val handled = runCatching {
                    VehicleController.gateway.setWindowsOpen(true)
                }.getOrDefault(false)
                if (!handled) {
                    OemWindowController.setWindowsClosedAsync(context, closed = false) { ok ->
                        Logx.i(LogTags.TASK, "自动任务打开所有车窗完成", "id" to task.id, "ok" to ok)
                    }
                }
            }
            ScheduledTasks.ACTION_URL -> {
                if (task.target.isNotBlank()) {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(task.target))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            // —— 2.0.25 新增动作 ——
            ScheduledTasks.ACTION_PEDESTRIAN_ON -> logAct(
                task, "开启行人警示音",
                com.cardesk.launcher.vehicle.leap.LeapActuator.pedestrian(true),
            )
            ScheduledTasks.ACTION_CHILD_LOCK_ON -> logAct(
                task, "开启儿童锁",
                com.cardesk.launcher.vehicle.leap.LeapActuator.childLock(true),
            )
            ScheduledTasks.ACTION_CHILD_LOCK_OFF -> logAct(
                task, "关闭儿童锁",
                com.cardesk.launcher.vehicle.leap.LeapActuator.childLock(false),
            )
            ScheduledTasks.ACTION_WINDOW_LOCK_ON -> logAct(
                task, "锁住车窗",
                com.cardesk.launcher.vehicle.leap.LeapActuator.windowLock(true),
            )
            ScheduledTasks.ACTION_WINDOW_LOCK_OFF -> logAct(
                task, "解锁车窗",
                com.cardesk.launcher.vehicle.leap.LeapActuator.windowLock(false),
            )
            ScheduledTasks.ACTION_MIRROR_FOLD -> logAct(
                task, "折叠后视镜",
                com.cardesk.launcher.vehicle.leap.LeapActuator.mirrorFold(true),
            )
            ScheduledTasks.ACTION_MIRROR_HEAT_ON -> logAct(
                task, "开启后视镜加热",
                com.cardesk.launcher.vehicle.leap.LeapActuator.mirrorHeat(true),
            )
            ScheduledTasks.ACTION_MIRROR_HEAT_OFF -> logAct(
                task, "关闭后视镜加热",
                com.cardesk.launcher.vehicle.leap.LeapActuator.mirrorHeat(false),
            )
            ScheduledTasks.ACTION_WIPER_MAINT -> logAct(
                task, "雨刷维护位",
                com.cardesk.launcher.vehicle.leap.LeapActuator.wiperMaintenance(true),
            )
            ScheduledTasks.ACTION_LIGHT_OFF -> logAct(
                task, "关闭所有灯光",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_ALL_LIGHT_OFF, true,
                ),
            )
            ScheduledTasks.ACTION_LIGHT_AUTO -> logAct(
                task, "自动大灯",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_AUTO_LIGHT, true,
                ),
            )
            ScheduledTasks.ACTION_LIGHT_LOW_ON -> logAct(
                task, "开近光",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_LOW_BEAM, true,
                ),
            )
            ScheduledTasks.ACTION_LIGHT_LOW_OFF -> logAct(
                task, "关近光",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_LOW_BEAM, false,
                ),
            )
            ScheduledTasks.ACTION_LIGHT_REAR_FOG_ON -> logAct(
                task, "开后雾灯",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_REAR_FOG, true,
                ),
            )
            ScheduledTasks.ACTION_LIGHT_REAR_FOG_OFF -> logAct(
                task, "关后雾灯",
                com.cardesk.launcher.vehicle.leap.LeapActuator.light(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_REAR_FOG, false,
                ),
            )
            ScheduledTasks.ACTION_SCENE_GUARD -> logAct(
                task, "守护模式",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_GUARD, true,
                ),
            )
            ScheduledTasks.ACTION_SCENE_REST -> logAct(
                task, "小憩模式",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_REST, true,
                ),
            )
            ScheduledTasks.ACTION_SCENE_CAMPING -> logAct(
                task, "露营模式",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_CAMPING, true,
                ),
            )
            ScheduledTasks.ACTION_SCENE_POWER_SAVE -> logAct(
                task, "省电模式",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_POWER_SAVE, true,
                ),
            )
            ScheduledTasks.ACTION_SCENE_SENTINEL_ON -> logAct(
                task, "开启哨兵",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_SENTINEL, true,
                ),
            )
            ScheduledTasks.ACTION_SCENE_SENTINEL_OFF -> logAct(
                task, "关闭哨兵",
                com.cardesk.launcher.vehicle.leap.LeapActuator.scene(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.EXTRA_SENTINEL, false,
                ),
            )
            ScheduledTasks.ACTION_HVAC_AUTO_OFF ->
                VehicleController.setAuto(false, deferUntilReady = true)
            ScheduledTasks.ACTION_HVAC_MAX ->
                VehicleController.toggleMaxFan()
            ScheduledTasks.ACTION_SET_TEMP_PASSENGER -> {
                val celsius = task.target.toFloatOrNull()?.coerceIn(16f, 32f) ?: 24f
                logAct(
                    task, "副驾温度 $celsius℃",
                    com.cardesk.launcher.vehicle.leap.LeapActuator
                        .setTempC(passenger = true, celsius = celsius),
                )
            }
            ScheduledTasks.ACTION_SET_FAN -> {
                val level = task.target.toIntOrNull()?.coerceIn(0, 7) ?: 3
                logAct(task, "风量 $level 档", com.cardesk.launcher.vehicle.leap.LeapActuator.setFan(level))
            }
            ScheduledTasks.ACTION_DEFROST_REAR_ON -> logAct(
                task, "开后除霜",
                com.cardesk.launcher.vehicle.leap.LeapActuator.setDefrost(front = false, on = true),
            )
            ScheduledTasks.ACTION_DEFROST_REAR_OFF -> logAct(
                task, "关后除霜",
                com.cardesk.launcher.vehicle.leap.LeapActuator.setDefrost(front = false, on = false),
            )
            ScheduledTasks.ACTION_DAY_MODE -> logAct(
                task, "切白天",
                com.cardesk.launcher.vehicle.leap.LeapActuator.dayNight(true),
            )
            ScheduledTasks.ACTION_NIGHT_MODE -> logAct(
                task, "切夜间",
                com.cardesk.launcher.vehicle.leap.LeapActuator.dayNight(false),
            )
            ScheduledTasks.ACTION_BACK_HOME -> logAct(
                task, "回桌面",
                com.cardesk.launcher.vehicle.leap.LeapIo.broadcastRaw(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.ACT_BACK_HOME,
                ),
            )
            // —— 2.0.26：增程能量 ——
            ScheduledTasks.ACTION_FORCE_CHARGE_ON -> logAct(
                task, "开启强制保电（先燃油优先）",
                com.cardesk.launcher.vehicle.leap.LeapActuator.forceCharge(true),
            )
            ScheduledTasks.ACTION_FORCE_CHARGE_OFF -> logAct(
                task, "关闭强制保电",
                com.cardesk.launcher.vehicle.leap.LeapActuator.forceCharge(false),
            )
            ScheduledTasks.ACTION_ENERGY_MODE_FUEL -> logAct(
                task, "切燃油优先",
                com.cardesk.launcher.vehicle.leap.LeapActuator.energyMode(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.POWER_MODE_FUEL,
                ),
            )
            ScheduledTasks.ACTION_ENERGY_MODE_EV -> logAct(
                task, "切纯电优先",
                com.cardesk.launcher.vehicle.leap.LeapActuator.energyMode(
                    com.cardesk.launcher.vehicle.leap.LeapSpec.POWER_MODE_EV,
                ),
            )
            ScheduledTasks.ACTION_HOTSPOT_ON,
            ScheduledTasks.ACTION_HOTSPOT_OFF,
            -> HotspotController.executeTaskAction(context, task)
            else -> {
                val pkg = task.target
                if (pkg.isNotBlank()) {
                    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                    }
                }
            }
        }
    }

    /**
     * 空调总电源开/关（2.0.23）。
     *
     * 先走免权限的 `leap.cabin.ac` 广播；广播没投递、而且车机状态确实与目标不符时，
     * 才退到 AdaptAPI 的切换（那条路本来就有真实回读，只是部分车机不让写）。
     */
    private fun hvacPower(on: Boolean) {
        if (com.cardesk.launcher.vehicle.leap.LeapActuator.acPower(on)) return
        val now = runCatching { VehicleController.state.power }.getOrNull()
        if (now != null && now == on) return
        Logx.i(LogTags.TASK, "空调广播未投递，改走 AdaptAPI 切换", "on" to on)
        VehicleController.togglePower()
    }
}
