package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 能量模式映射（`strCar1609` → 标签 / 广播 state）。
 *
 * 值域依据：车友 `com.car.leaptool` 的 `i1` 枚举
 * （`PURE_ELECTRIC_PRIORITY` f=0 i=3 / `FUEL_PRIORITY` f=1 i=2 /
 * `EXTREME_PURE_ELECTRIC` f=2 i=1）与 `j1.k()` 读 `strCar1609` 的写法。
 */
class EnergyModeTest {

    @Test
    fun settingValueMapsToLabel() {
        assertEquals("纯电优先", EnergyMode.labelForSetting(LeapSpec.POWER_SET_EV))
        assertEquals("燃油优先", EnergyMode.labelForSetting(LeapSpec.POWER_SET_FUEL))
        assertEquals("极限纯电", EnergyMode.labelForSetting(LeapSpec.POWER_SET_EV_EXTREME))
    }

    @Test
    fun unknownSettingValueIsNull() {
        // 读不到（纯电车型没有这个键）/ 越界值都不猜
        assertNull(EnergyMode.labelForSetting(null))
        assertNull(EnergyMode.labelForSetting(-1))
        assertNull(EnergyMode.labelForSetting(3))
        assertNull(EnergyMode.labelForSetting(253))
    }

    @Test
    fun settingValueIsNotBroadcastState() {
        // 两套值域差一位：混用会把「燃油优先」和「极限纯电」对调。
        assertEquals(LeapSpec.POWER_SET_FUEL, EnergyMode.settingForLabel("燃油优先"))
        assertEquals(LeapSpec.POWER_SET_EV_EXTREME, EnergyMode.settingForLabel("极限纯电"))
        assertEquals(LeapSpec.POWER_SET_EV, EnergyMode.settingForLabel("纯电优先"))

        assertEquals(LeapSpec.POWER_MODE_FUEL, EnergyMode.broadcastStateForLabel("燃油优先"))
        assertEquals(LeapSpec.POWER_MODE_EV_EXTREME, EnergyMode.broadcastStateForLabel("极限纯电"))
        assertEquals(LeapSpec.POWER_MODE_EV, EnergyMode.broadcastStateForLabel("纯电优先"))
    }

    @Test
    fun labelRoundTrip() {
        for (label in listOf(EnergyMode.LABEL_EV, EnergyMode.LABEL_FUEL, EnergyMode.LABEL_EV_EXTREME)) {
            val setting = EnergyMode.settingForLabel(label)
            assertEquals(label, EnergyMode.labelForSetting(setting))
        }
        assertNull(EnergyMode.settingForLabel("运动"))
        assertNull(EnergyMode.broadcastStateForLabel(null))
    }

    @Test
    fun statusKeyIsRegistered() {
        // 探测「是不是零跑车机」靠这份键清单；能量模式也必须有值可读
        assertEquals(true, LeapSpec.STATUS_KEYS.contains(LeapSpec.ST_POWER_MODE))
        assertEquals("strCar1609", LeapSpec.ST_POWER_MODE)
    }
}
