package com.cardesk.launcher.core

import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.leap.LeapSignals
import com.cardesk.launcher.vehicle.leap.LeapState
import com.cardesk.launcher.vehicle.signal.SignalKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutomationEngineTest {

    @Before
    fun setUp() {
        AutomationEngine.resetState()
    }

    @Test
    fun `new presets disabled and unsafe automatic actions rejected`() {
        assertTrue(ScheduledTasks.examplePresets().all { !it.enabled })
        assertTrue(!ScheduledTasks.isAutomaticActionAllowed(ScheduledTasks.ACTION_PEDESTRIAN_OFF))
        assertTrue(!ScheduledTasks.isAutomaticActionAllowed(ScheduledTasks.ACTION_DRIVE_MODE))
        assertTrue(ScheduledTasks.isAutomaticActionAllowed(ScheduledTasks.ACTION_HVAC_AC_OFF))
    }

    @Test
    fun `temperature thresholds trigger seat heat and vent with edge and cooldown`() {
        val presets = ScheduledTasks.examplePresets().map { it.copy(enabled = true) }
        val heatTask = presets.first { it.condition == ScheduledTasks.COND_TEMP_LT }
        val ventTask = presets.first { it.condition == ScheduledTasks.COND_TEMP_GT }
        val rules = listOf(heatTask, ventTask)

        // Normal temp: nothing fires
        assertTrue(AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 20f), 1_000L).isEmpty())

        // Cold temp <= 10C: seat heat fires
        val coldFired = AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 9f), 2_000L)
        assertEquals(listOf(heatTask.id), coldFired.map { it.id })

        // Still cold: edge already true, does not re-fire
        assertTrue(AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 8f), 3_000L).isEmpty())

        // Warm up > 10C, then drop again within cooldown -> suppressed
        assertTrue(AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 15f), 4_000L).isEmpty())
        assertTrue(AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 9f), 5_000L).isEmpty())

        // Warm up > 10C, then drop after 300s cooldown -> fires again
        assertTrue(AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 15f), 305_000L).isEmpty())
        val refired = AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 9f), 306_000L)
        assertEquals(listOf(heatTask.id), refired.map { it.id })

        // Hot temp >= 28C: seat vent fires
        val hotFired = AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(tempC = 29f), 400_000L)
        assertEquals(listOf(ventTask.id), hotFired.map { it.id })
    }

    @Test
    fun `aqi thresholds switch inner and outside circulation`() {
        val presets = ScheduledTasks.examplePresets().map { it.copy(enabled = true) }
        val innerTask = presets.first { it.condition == ScheduledTasks.COND_AQI_GT }
        val outsideTask = presets.first { it.condition == ScheduledTasks.COND_AQI_LT }
        val rules = listOf(innerTask, outsideTask)

        // AQI = 120 -> inner circulation
        val dirty = AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(aqiIndoor = 120), 1_000L)
        assertEquals(listOf(innerTask.id), dirty.map { it.id })

        // AQI = 40 -> outside circulation
        val clean = AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(aqiIndoor = 40), 2_000L)
        assertEquals(listOf(outsideTask.id), clean.map { it.id })
    }

    @Test
    fun `presets round trip through json`() {
        val presets = ScheduledTasks.examplePresets().map { it.copy(enabled = true) }
        val decoded = ScheduledTasks.decode(ScheduledTasks.encode(presets))
        assertEquals(presets.size, decoded.size)
        // 按条件找，不按固定下标 —— 预置列表前面加过「开机 45 秒关行人警示音」，
        // 旧的下标断言会指向错的那条（曾经误报过一次）。
        val heat = decoded.first { it.condition == ScheduledTasks.COND_TEMP_LT }
        assertEquals(10f, heat.threshold, 0.01f)
        assertEquals(ScheduledTasks.ACTION_SEAT_HEAT_DRIVER, heat.action)
        val aqiInner = decoded.first { it.condition == ScheduledTasks.COND_AQI_GT }
        assertEquals(100f, aqiInner.threshold, 0.01f)
        assertEquals(ScheduledTasks.ACTION_CIRC_INNER, aqiInner.action)
        val lockPreset = decoded.first { it.condition == ScheduledTasks.COND_LOCK_CAR }
        assertEquals(ScheduledTasks.ACTION_CLOSE_WINDOWS, lockPreset.action)
        assertEquals(ScheduledTasks.COOLDOWN_POWER_EVENT, lockPreset.cooldownSeconds)
    }

    @Test
    fun `ignition off triggers only on powered to off transition`() {
        val rule = ScheduledTask(
            id = "ign-off-close",
            condition = ScheduledTasks.COND_IGNITION_OFF,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            cooldownSeconds = ScheduledTasks.COOLDOWN_POWER_EVENT,
        )
        val rules = listOf(rule)

        // Booting directly into CONVENIENCE (unlocking parked car) must NOT falsely fire
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                1_000L,
            ).isEmpty(),
        )

        // Start driving -> still no ignition-off trigger
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_DRIVING),
                2_000L,
            ).isEmpty(),
        )

        // Brief UNKNOWN reading must not lose previous DRIVING state
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_UNKNOWN),
                2_500L,
            ).isEmpty(),
        )

        // Turn off engine: DRIVING -> CONVENIENCE fires once
        val fired = AutomationEngine.evaluate(
            rules,
            AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
            3_000L,
        )
        assertEquals(listOf(rule.id), fired.map { it.id })

        // Staying in CONVENIENCE does not re-fire
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                4_000L,
            ).isEmpty(),
        )

        // ACTIVE -> INACTIVE after 10s cooldown fires again
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ACTIVE),
                14_000L,
            ).isEmpty(),
        )
        val firedAgain = AutomationEngine.evaluate(
            rules,
            AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_INACTIVE),
            15_000L,
        )
        assertEquals(listOf(rule.id), firedAgain.map { it.id })

        // Unlocking parked car: ABANDON -> INACTIVE -> CONVENIENCE (upward) must NOT fire
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
                30_000L,
            ).isEmpty(),
        )
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_INACTIVE),
                31_000L,
            ).isEmpty(),
        )
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                32_000L,
            ).isEmpty(),
        )

        // Powering off from CONVENIENCE -> INACTIVE ("已熄火") MUST fire
        val convenienceToOff = AutomationEngine.evaluate(
            rules,
            AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_INACTIVE),
            33_000L,
        )
        assertEquals(listOf(rule.id), convenienceToOff.map { it.id })
    }

    @Test
    fun `lock car triggers only on transition to abandon`() {
        val rule = ScheduledTask(
            id = "lock-close",
            condition = ScheduledTasks.COND_LOCK_CAR,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            cooldownSeconds = ScheduledTasks.COOLDOWN_POWER_EVENT,
        )
        val rules = listOf(rule)

        // Booting directly in ABANDON must NOT falsely fire
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
                1_000L,
            ).isEmpty(),
        )

        // Unlock & enter car -> CONVENIENCE
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                2_000L,
            ).isEmpty(),
        )

        // Leave & lock car: CONVENIENCE -> ABANDON fires once
        val fired = AutomationEngine.evaluate(
            rules,
            AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
            3_000L,
        )
        assertEquals(listOf(rule.id), fired.map { it.id })

        // Staying in ABANDON does not re-fire
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
                4_000L,
            ).isEmpty(),
        )

        // Re-enter and lock again after 10s cooldown -> fires again
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                14_000L,
            ).isEmpty(),
        )
        val firedAgain = AutomationEngine.evaluate(
            rules,
            AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
            15_000L,
        )
        assertEquals(listOf(rule.id), firedAgain.map { it.id })
    }

    @Test
    fun `ignition off and lock car labels and json round trip`() {
        val t1 = ScheduledTask(
            id = "t-ign",
            condition = ScheduledTasks.COND_IGNITION_OFF,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            cooldownSeconds = ScheduledTasks.COOLDOWN_POWER_EVENT,
        )
        val t2 = ScheduledTask(
            id = "t-lock",
            condition = ScheduledTasks.COND_LOCK_CAR,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            cooldownSeconds = ScheduledTasks.COOLDOWN_POWER_EVENT,
        )
        val t3 = ScheduledTask(
            id = "t-unlock",
            condition = ScheduledTasks.COND_UNLOCK_CAR,
            action = ScheduledTasks.ACTION_CHILD_LOCK_OFF,
            cooldownSeconds = ScheduledTasks.COOLDOWN_POWER_EVENT,
        )
        assertEquals("车辆熄火时", ScheduledTasks.conditionLabel(t1))
        assertEquals("车辆上锁时", ScheduledTasks.conditionLabel(t2))
        assertEquals("车辆解锁时", ScheduledTasks.conditionLabel(t3))
        assertEquals("关闭所有车窗", ScheduledTasks.actionLabel(t1))
        assertEquals("关闭儿童锁", ScheduledTasks.actionLabel(t3))
        val back = ScheduledTasks.decode(ScheduledTasks.encode(listOf(t1, t2, t3)))
        assertEquals(listOf(t1, t2, t3), back)
    }

    // ---------------------------------------------------------------- 2.0.23 新增条件

    @Test
    fun `time range parse and wrap around midnight`() {
        val morning = AutomationEngine.parseTimeRange("07:00-09:00")
        assertEquals(7 * 60 to 9 * 60, morning)
        assertTrue(AutomationEngine.inTimeRange(8 * 60, morning!!.first, morning.second))
        assertTrue(!AutomationEngine.inTimeRange(10 * 60, morning.first, morning.second))

        val night = AutomationEngine.parseTimeRange("22:00-06:00")!!
        // 23:00 落在跨零点区间内，02:00 也在，12:00 不在
        assertTrue(AutomationEngine.inTimeRange(23 * 60, night.first, night.second))
        assertTrue(AutomationEngine.inTimeRange(2 * 60, night.first, night.second))
        assertTrue(!AutomationEngine.inTimeRange(12 * 60, night.first, night.second))

        // 格式不对 → null（条件判为不成立，不误触发）
        assertEquals(null, AutomationEngine.parseTimeRange("07:00~09:00"))
        assertEquals(null, AutomationEngine.parseTimeRange("25:00-09:00"))
    }

    @Test
    fun `gear and drive mode conditions match`() {
        val gearPark = ScheduledTask(
            id = "t-gear",
            condition = ScheduledTasks.COND_GEAR_EQ,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            target = "P",
        )
        assertEquals(
            true,
            AutomationEngine.matches(gearPark, AutomationEngine.Snapshot(gear = "P")),
        )
        assertEquals(
            false,
            AutomationEngine.matches(gearPark, AutomationEngine.Snapshot(gear = "D")),
        )
        // 读不到挡位 → null（不改状态、不误触发）
        assertEquals(null, AutomationEngine.matches(gearPark, AutomationEngine.Snapshot()))

        // AdaptAPI 的经济模式（570491137）对应广播档位 4
        assertEquals(4, AutomationEngine.leapModeOf(com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO))
        assertEquals(0, AutomationEngine.leapModeOf(com.cardesk.launcher.vehicle.DriveMode.SELECTION_COMFORT))
        assertEquals(1, AutomationEngine.leapModeOf(com.cardesk.launcher.vehicle.DriveMode.SELECTION_SPORT))
        assertEquals(-1, AutomationEngine.leapModeOf(com.cardesk.launcher.vehicle.DriveMode.SELECTION_SNOW))

        val ecoTask = ScheduledTask(
            id = "t-mode",
            condition = ScheduledTasks.COND_DRIVE_MODE_EQ,
            action = ScheduledTasks.ACTION_CLOSE_WINDOWS,
            target = "4",
        )
        assertEquals(
            true,
            AutomationEngine.matches(
                ecoTask,
                AutomationEngine.Snapshot(
                    driveModeRaw = com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO,
                ),
            ),
        )
    }

    @Test
    fun `gear condition retriggers on every shift even with old cooldown value`() {
        // 用户旧任务里存的是 cooldownSeconds = 10；D→N→D 快速换挡不能只动第一次。
        val dTask = ScheduledTask(
            id = "t-d",
            condition = ScheduledTasks.COND_GEAR_EQ,
            action = ScheduledTasks.ACTION_CHILD_LOCK_ON,
            target = "D",
            cooldownSeconds = 10,
        )
        val nTask = ScheduledTask(
            id = "t-n",
            condition = ScheduledTasks.COND_GEAR_EQ,
            action = ScheduledTasks.ACTION_CHILD_LOCK_OFF,
            target = "N",
            cooldownSeconds = 10,
        )
        val rules = listOf(dTask, nTask)

        assertEquals(
            listOf("t-d"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(gear = "D"), 1_000L)
                .map { it.id },
        )
        assertEquals(
            listOf("t-n"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(gear = "N"), 2_000L)
                .map { it.id },
        )
        // 2 秒后回到 D：旧逻辑会被 10 秒冷却吞掉，这里必须重新触发。
        assertEquals(
            listOf("t-d"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(gear = "D"), 3_000L)
                .map { it.id },
        )
        assertEquals(
            listOf("t-n"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(gear = "N"), 4_000L)
                .map { it.id },
        )
        assertEquals(0, ScheduledTasks.defaultCooldown(ScheduledTasks.COND_GEAR_EQ))
    }

    @Test
    fun `cool-down blocked edge is not consumed while condition stays true`() {
        val task = ScheduledTask(
            id = "t-temp",
            condition = ScheduledTasks.COND_TEMP_LT,
            action = ScheduledTasks.ACTION_SEAT_HEAT_DRIVER,
            target = "2",
            threshold = 10f,
            cooldownSeconds = 300,
        )
        assertEquals(
            listOf("t-temp"),
            AutomationEngine.evaluate(listOf(task), AutomationEngine.Snapshot(tempC = 9f), 1_000L)
                .map { it.id },
        )
        // 温度回升再降，但还在 300 秒冷却里：不触发
        AutomationEngine.evaluate(listOf(task), AutomationEngine.Snapshot(tempC = 15f), 2_000L)
        assertTrue(
            AutomationEngine.evaluate(listOf(task), AutomationEngine.Snapshot(tempC = 9f), 3_000L)
                .isEmpty(),
        )
        // 条件一直成立，冷却结束后应该补触发一次；旧逻辑在这里永远不会再触发。
        assertEquals(
            listOf("t-temp"),
            AutomationEngine.evaluate(listOf(task), AutomationEngine.Snapshot(tempC = 9f), 302_000L)
                .map { it.id },
        )
    }

    @Test
    fun `repeat count round trips and old tasks default to once`() {
        val five = ScheduledTask(
            id = "t-repeat",
            condition = ScheduledTasks.COND_GEAR_EQ,
            action = ScheduledTasks.ACTION_CHILD_LOCK_ON,
            target = "D",
            repeatCount = 5,
        )
        val decoded = ScheduledTasks.decode(ScheduledTasks.encode(listOf(five))).single()
        assertEquals(5, decoded.repeatCount)
        assertEquals("5 次", ScheduledTasks.repeatLabel(decoded.repeatCount))

        val infinite = five.copy(repeatCount = ScheduledTasks.REPEAT_INFINITE)
        val decodedInfinite = ScheduledTasks.decode(ScheduledTasks.encode(listOf(infinite))).single()
        assertEquals(ScheduledTasks.REPEAT_INFINITE, decodedInfinite.repeatCount)
        assertEquals("无限", ScheduledTasks.repeatLabel(decodedInfinite.repeatCount))

        // 旧 JSON 没有 repeatCount 字段：默认 1 次，行为不变
        val legacy = ScheduledTasks.fromJson(
            mapOf(
                "id" to "legacy",
                "condition" to ScheduledTasks.COND_GEAR_EQ,
                "action" to ScheduledTasks.ACTION_CHILD_LOCK_ON,
                "target" to "D",
            ),
        )
        assertEquals(ScheduledTasks.REPEAT_ONCE, legacy?.repeatCount)
    }

    @Test
    fun `switching choice conditions reseeds target`() {
        // 从座椅档位（target = 2）切到「挡位为」：2 不是合法挡位，必须重置成 P
        assertEquals("P", ScheduledTasks.defaultChoice(ScheduledTasks.COND_GEAR_EQ, "2"))
        assertEquals("D", ScheduledTasks.defaultChoice(ScheduledTasks.COND_GEAR_EQ, "d"))
        assertEquals("4", ScheduledTasks.defaultChoice(ScheduledTasks.COND_DRIVE_MODE_EQ, "4"))
        assertEquals("0", ScheduledTasks.defaultChoice(ScheduledTasks.COND_DRIVE_MODE_EQ, "9"))
        assertEquals(
            "22:00-06:00",
            ScheduledTasks.defaultChoice(ScheduledTasks.COND_TIME_RANGE, "22:00-06:00"),
        )
        assertEquals(
            ScheduledTasks.DEFAULT_TIME_RANGE,
            ScheduledTasks.defaultChoice(ScheduledTasks.COND_TIME_RANGE, "abc"),
        )
        // 温度动作：非法/越界的旧 target 要换成 24
        assertEquals("24", ScheduledTasks.defaultActionTarget(ScheduledTasks.ACTION_SET_TEMP_DRIVER, "2"))
        assertEquals("26", ScheduledTasks.defaultActionTarget(ScheduledTasks.ACTION_SET_TEMP_DRIVER, "26"))
        assertEquals(
            "24",
            ScheduledTasks.defaultActionTarget(ScheduledTasks.ACTION_SET_TEMP_DRIVER, "40"),
        )
    }

    @Test
    fun `lock and unlock edges drive child lock by real lock signal`() {
        val lockTask = ScheduledTask(
            id = "lock-child-on",
            condition = ScheduledTasks.COND_LOCK_CAR,
            action = ScheduledTasks.ACTION_CHILD_LOCK_ON,
            cooldownSeconds = 0,
        )
        val unlockTask = ScheduledTask(
            id = "unlock-child-off",
            condition = ScheduledTasks.COND_UNLOCK_CAR,
            action = ScheduledTasks.ACTION_CHILD_LOCK_OFF,
            cooldownSeconds = 0,
        )
        val rules = listOf(lockTask, unlockTask)

        // 冷启动时车已经锁着：第一帧只建立基线，不能立刻补一次「上锁」
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(locked = true),
                1_000L,
            ).isEmpty(),
        )
        // 解锁：true -> false，解锁任务触发
        assertEquals(
            listOf("unlock-child-off"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(locked = false), 2_000L)
                .map { it.id },
        )
        // 上锁：false -> true，上锁任务触发
        assertEquals(
            listOf("lock-child-on"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(locked = true), 3_000L)
                .map { it.id },
        )
        // 一直锁着不再重复触发
        assertTrue(
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(locked = true), 4_000L)
                .isEmpty(),
        )
        // 反复解锁上锁，每次都是独立事件
        assertEquals(
            listOf("unlock-child-off"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(locked = false), 5_000L)
                .map { it.id },
        )
        assertEquals(
            listOf("lock-child-on"),
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(locked = true), 6_000L)
                .map { it.id },
        )
    }

    @Test
    fun `lock and unlock fall back to ignition when lock signal is missing`() {
        val lockTask = ScheduledTask(
            id = "lock-fallback",
            condition = ScheduledTasks.COND_LOCK_CAR,
            action = ScheduledTasks.ACTION_CHILD_LOCK_ON,
            cooldownSeconds = 0,
        )
        val unlockTask = ScheduledTask(
            id = "unlock-fallback",
            condition = ScheduledTasks.COND_UNLOCK_CAR,
            action = ScheduledTasks.ACTION_CHILD_LOCK_OFF,
            cooldownSeconds = 0,
        )
        val rules = listOf(lockTask, unlockTask)

        // 行驶中：两条件都不成立
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_DRIVING),
                1_000L,
            ).isEmpty(),
        )
        // 离车（ABANDON）：按上锁处理
        assertEquals(
            listOf("lock-fallback"),
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_ABANDON),
                2_000L,
            ).map { it.id },
        )
        // 解锁上车（ABANDON -> CONVENIENCE）：按解锁处理
        assertEquals(
            listOf("unlock-fallback"),
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                3_000L,
            ).map { it.id },
        )
        // 行车中熄火（DRIVING -> CONVENIENCE）不是解锁，不能触发关童锁
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_DRIVING),
                4_000L,
            ).isEmpty(),
        )
        assertTrue(
            AutomationEngine.evaluate(
                rules,
                AutomationEngine.Snapshot(ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE),
                5_000L,
            ).isEmpty(),
        )
    }
    @Test
    fun unknownMotionNeverReplaysAnEdgeOnRecovery() {
        val rule = ScheduledTask(id = "gear-gap", condition = ScheduledTasks.COND_GEAR_EQ,
            action = ScheduledTasks.ACTION_HVAC_AC_OFF, target = "D", enabled = true)
        val speed = ScheduledTask(id = "speed-gap", condition = ScheduledTasks.COND_SPEED_ZERO,
            action = ScheduledTasks.ACTION_HVAC_AC_OFF, enabled = true)
        val rules = listOf(rule, speed)
        fun tick(g: String?, v: Int?, now: Long) =
            AutomationEngine.evaluate(rules, AutomationEngine.Snapshot(gear = g, speedKmh = v), now)
        assertTrue(tick("N", 20, 1000).isEmpty())
        assertTrue(tick("D?", -1, 2000).isEmpty())
        assertTrue(tick("D", 0, 3000).isEmpty())
        assertTrue(tick("N", 20, 4000).isEmpty())
        assertEquals(setOf(rule.id, speed.id), tick("D", 0, 400_000).map { it.id }.toSet())
        val key = com.cardesk.launcher.vehicle.signal.SignalKey.GEAR
        assertTrue(!AutomationEngine.motionFresh(true, null, 1, key))
        assertTrue(!AutomationEngine.motionFresh(true, 1000, 16001, key))
        assertTrue(AutomationEngine.motionFresh(true, 1000, 16000, key))
        assertTrue(!AutomationEngine.legacyMotionAllowed(false, true, true)) // simulated -> real
        assertTrue(!AutomationEngine.legacyMotionAllowed(true, false, true)) // C11 -> legacy
        assertTrue(!AutomationEngine.legacyMotionAllowed(false, false, false)) // unavailable/Mock
        assertTrue(AutomationEngine.legacyMotionAllowed(false, false, true))
    }

    @Test
    fun speedVetoBetweenTicksCannotTriggerARecoveredZero() {
        val rule = ScheduledTask(id = "hidden-gap", condition = ScheduledTasks.COND_SPEED_ZERO,
            action = ScheduledTasks.ACTION_HVAC_AC_OFF, enabled = true)
        fun tick(speed: Int, fence: Long, now: Long) = AutomationEngine.evaluate(listOf(rule),
            AutomationEngine.Snapshot(speedKmh = speed, speedFenceAt = fence), now)
        assertTrue(tick(20, 0, 1000).isEmpty())
        assertTrue(tick(0, 1500, 2000).isEmpty()) // Veto and recovery both happened between ticks.
        assertTrue(tick(0, 1500, 3000).isEmpty())
        assertTrue(tick(20, 1500, 4000).isEmpty())
        assertEquals(listOf(rule.id), tick(0, 1500, 400000).map { it.id })
    }

    @Test
    fun outOfOrderInvalidSpeedStillFencesRecoveredZero() {
        val base = 1_700_000_000_000L
        val moving = "1700000000.000 D/tag: eventId: 10104 value: 20"
        val invalid = "1700000001.000 D/tag: eventId: 10104 value: -1"
        val stopped = "1700000002.000 D/tag: eventId: 10104 value: 0"
        val first = LeapSignals.merge(LeapState(), listOf(moving), base).first
        val rule = ScheduledTask(id = "mixed-gap", condition = ScheduledTasks.COND_SPEED_ZERO,
            action = ScheduledTasks.ACTION_HVAC_AC_OFF, enabled = true)
        fun tick(s: LeapState, now: Long) = AutomationEngine.evaluate(listOf(rule),
            AutomationEngine.Snapshot(speedKmh = s.freshNumber(SignalKey.SPEED_KMH, now)?.toInt(),
                speedFenceAt = maxOf(s.speedVetoAt, s.motionGapAt)), now)
        assertTrue(tick(first, base).isEmpty())

        // Mixed file + ADB input need not be globally sorted.
        val recovered = LeapSignals.merge(first, listOf(stopped, invalid), base + 2000).first
        val chronological = LeapSignals.merge(first, listOf(invalid, stopped), base + 2000).first
        assertEquals(base + 1000, recovered.speedVetoAt)
        assertEquals(chronological.observations, recovered.observations)
        assertEquals(base + 2000, recovered.freshObservation(SignalKey.SPEED_KMH, base + 2000)?.timestampMs)
        assertEquals(0, recovered.freshNumber(SignalKey.SPEED_KMH, base + 2000)?.toInt())
        assertTrue(tick(recovered, base + 2000).isEmpty()) // Recovery, not a new edge.

        val replay = LeapSignals.merge(recovered, listOf(moving,
            "1700000001.000 D/tag: eventId: 10104 value: 30", invalid), base + 3000).first
        assertEquals(recovered.speedVetoAt, replay.speedVetoAt)
        assertEquals(recovered.observations, replay.observations)
        assertTrue(tick(replay, base + 3000).isEmpty())
    }

}
