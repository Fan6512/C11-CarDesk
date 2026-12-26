package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `LeapSignals` 的纯函数单测（2.0.24）。
 *
 * 这一层是整条车辆信息链路上**唯一不碰 IO** 的部分：日志怎么来的（直读 logcat /
 * `/sdcard/leap_logcat` 文件 / ADB shell）三条通道都可能失败，但只要有一行日志进来，
 * 这里的规则必须是对的 —— 所以规则本身用真车日志的**原文形状**钉住。
 */
class LeapSignalsTest {

    private fun merge(vararg lines: String): LeapState {
        val (state, _) = LeapSignals.merge(LeapState(), lines.toList(), 1_000L)
        return state
    }

    @Test
    fun `仪表车速与轮速都收 仪表优先`() {
        // 只有 ESC 轮速（11166）时也能出数
        assertEquals(61.8f, merge("onMessage serviceId: 1 eventId: 11166 value: 61.8").speedKmh)
        // 仪表车速（10104）到了就覆盖轮速
        assertEquals(
            63f,
            merge(
                "onMessage serviceId: 1 eventId: 11166 value: 61.8",
                "onMessage serviceId: 1 eventId: 10104 value: 63",
            ).speedKmh,
        )
    }

    @Test
    fun `总里程走 10103 而不是 KMA`() {
        val s = merge(
            // 能量页那份里程（小计口径）
            "--------node_name:KMA--------setTextContent:120",
            "onMessage serviceId: 36931 instanceId: 36932 eventId: 10103 value: 12480",
        )
        assertEquals(12480, s.odometerKm)
        assertEquals(120f, s.tripKm)
    }

    @Test
    fun `SOE 不属于 SOC 保留真实电量与百分比兜底`() {
        assertNull(merge("eventId: 3162 value: 71").socPercent)
        assertEquals(71, merge("eventId: 3165 value: 71").socPercent)
        assertEquals(68, merge("eventId: 3165 value: 71", "eventId: 3160 value: 68").socPercent)
        assertEquals(68, merge("eventId: 3162 value: 71", "eventId: 3160 value: 68").socPercent)
        assertEquals(68, merge("eventId: 3160 value: 68", "eventId: 3162 value: 0").socPercent)
    }

    @Test
    fun `增程油量与电量分开 不互相顶替`() {
        val s = merge("eventId: 3160 value: 68", "eventId: 3161 value: 42")
        assertEquals("电量" to 68, "电量" to s.socPercent)
        assertEquals("油量" to 42, "油量" to s.fuelPercent)
        // 纯电车只推 SOC，油量必须是 null（否则界面会把电量写成油量）
        assertNull(merge("eventId: 3160 value: 55").fuelPercent)
    }

    @Test
    fun `环境温度与主驾设定温度分离 PTC 不能兜底`() {
        assertNull(merge("eventId: 33110 value: 55").outsideTempC)
        assertNull(merge("eventId: 28110 value: 26").tempDriverC)
        assertNull(merge("eventId: 28110 value: 70").tempDriverC)
        assertEquals(4f, merge("eventId: 16106 value: 4", "eventId: 33110 value: 55").outsideTempC)
        val s = merge(
            "--------node_name:LeftTempValue--------setTextContent:22",
            "eventId: 33110 value: 55", "eventId: 28110 value: 4", "eventId: 33110 value: 50",
        )
        assertEquals(4f, s.outsideTempC)
        assertEquals(22f, s.tempDriverC)
    }

    @Test
    fun `锁车优先走 9144`() {
        assertEquals(true, merge("eventId: 9144 value: 1").locked)
        assertEquals(false, merge("eventId: 9144 value: 1", "eventId: 9144 value: 0").locked)
    }

    @Test
    fun `增程式能耗行 油耗与电耗都对_RE_ELEC_MILE不再当续航`() {
        val line = "updateEnergyData: RE_ELEC_MILE: 386 RE_AVERAGE_OIL_CONSUME: 6.8 " +
            "EV_AVERAGE_CONSUME: 15.2"
        val s = merge(line)
        // RE_ELEC_MILE 是**本程纯电行驶里程**（小计，越开越多），不是剩余续航。
        // 2.0.36 起忽略它 —— 之前拿它当续航，实车上状态栏里程越开越大。
        assertNull(s.rangeKm)
        assertEquals(6.8f, s.avgOilL100)
        assertEquals(15.2f, s.avgKwh)
    }

    @Test
    fun `纯电能耗行只解电耗_EV_MILE是小计里程`() {
        val line = "updateEnergyData: EV_MILE: 420 EV_TIME: 360 EV_AVERAGE_CONSUME: 13.5"
        val s = merge(line)
        assertNull(s.rangeKm)
        assertEquals(13.5f, s.avgKwh)
    }

    @Test
    fun `剩余续航只认 301 与 XML 动态续航`() {
        assertEquals(386, merge("eventId: 301 value: 386").rangeKm)
        assertEquals(402, merge("--------node_name:rangeDynamic--------setTextContent:402").rangeKm)
        // 小计里程行不能把上面读到的续航覆盖掉
        val s = merge(
            "eventId: 301 value: 386",
            "updateEnergyData: RE_ELEC_MILE: 42 RE_AVERAGE_OIL_CONSUME: 6.8 EV_AVERAGE_CONSUME: 15.2",
        )
        assertEquals(386, s.rangeKm)
    }

    @Test
    fun `剩余续航与充电状态`() {
        assertEquals(321, merge("CHARGE_REMAIN_DISTANCE ### 321").rangeKm)
        assertEquals(true, merge("mChargingState = 1").charging)
        assertEquals(false, merge("mChargingState = 0").charging)
        assertEquals(12f, merge("mCurElectricity = 12").packAmpA)
    }

    @Test
    fun `瞬时功率由电压乘电流派生`() {
        // 345.2V × 100A = 34.52kW；电流为负表示充电
        val drive = merge(
            "--------node_name:TCVolt--------setTextContent:345.2",
            "--------node_name:TCCurrent--------setTextContent:100",
        )
        assertEquals(345.2f, drive.packVoltV)
        assertEquals(34.52f, drive.powerKw!!, 0.01f)

        val charge = merge(
            "--------node_name:TCVolt--------setTextContent:345.2",
            "--------node_name:TCCurrent--------setTextContent:-50",
        )
        assertEquals(-17.26f, charge.powerKw!!, 0.01f)
        assertTrue("充电时功率应为负", charge.powerKw!! < 0f)
    }

    @Test
    fun `四轮胎压与胎温一起收`() {
        val s = merge(
            "TPMSBean{pos=0 singleTirePress=240 singleTireTemp=25}",
            "TPMSBean{pos=1 singleTirePress=241 singleTireTemp=26}",
            "TPMSBean{pos=2 singleTirePress=238 singleTireTemp=24}",
            "TPMSBean{pos=3 singleTirePress=235 singleTireTemp=23}",
        )
        assertEquals(240f, s.tiresKpa!![0])
        assertEquals(241f, s.tiresKpa!![1])
        assertEquals(238f, s.tiresKpa!![2])
        assertEquals(235f, s.tiresKpa!![3])
        assertEquals(25f, s.tireTempsC!![0])
        assertEquals(23f, s.tireTempsC!![3])
    }

    @Test
    fun `没有数据时字段保持 null 不编造`() {
        val s = merge("E/SomeTag: nothing interesting here")
        assertNull(s.speedKmh)
        assertNull(s.socPercent)
        assertNull(s.odometerKm)
        assertNull(s.powerKw)
        assertNull(s.tiresKpa)
        assertTrue("空白日志不应该被当成有数据", !s.known)
    }
}
