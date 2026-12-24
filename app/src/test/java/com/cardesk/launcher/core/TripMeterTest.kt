package com.cardesk.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * `TripMeter` 单测（2.0.36）。
 *
 * 规则只有四条，但每条错了都会让卡片上那个「本程」说假话：
 * - 没数据 → `null`（界面 `--`），不拿 0 冒充；
 * - 只有车速 → 按秒积分；
 * - 有总里程 → 差值为地板、积分为小数；
 * - 总里程倒退（换表 / 复位）→ 重设基线，不出负数。
 */
class TripMeterTest {

    @Before
    fun setUp() {
        TripMeter.reset()
    }

    /**
     * 真实调用是 1 Hz（`currentVehicleInfo` 每秒一次），测试也按 1 秒步进。
     *
     * @param lastOdometer 最后一拍才用的总里程（模拟「跑够 1 km，仪表跨格」）
     */
    private fun drive(
        seconds: Int,
        odometerKm: Int?,
        speedKmh: Float,
        startAt: Long = 1_000L,
        lastOdometer: Int? = odometerKm,
    ): Double? {
        var t = startAt
        TripMeter.onTick(odometerKm, 0f, t)
        var km: Double? = null
        for (i in 1..seconds) {
            t += 1_000L
            val odo = if (i == seconds) lastOdometer else odometerKm
            km = TripMeter.onTick(odo, speedKmh, t)
        }
        return km
    }

    @Test
    fun `没有任何数据时返回 null`() {
        assertNull(TripMeter.onTick(null, null, 1_000L))
    }

    @Test
    fun `只有车速时按秒积分`() {
        // 36 km/h 跑 10 秒 = 0.1 km
        val km = drive(10, null, 36f)
        assertEquals(0.1, km!!, 0.005)
    }

    @Test
    fun `总里程给地板 积分补小数`() {
        // 50 km/h 跑 100 秒 ≈ 1.39 km，仪表最后一拍才跨到 12481（差值 1.0）
        // → 取 1.39（地板 1.0，最多超出 0.99）
        val km = drive(100, 12_480, 50f, lastOdometer = 12_481)
        assertEquals(1.39, km!!, 0.02)
    }

    @Test
    fun `不足一公里时仪表没动也不显示 0`() {
        // 30 km/h 跑 60 秒 = 0.5 km，仪表还停在 12480
        val km = drive(60, 12_480, 30f)
        assertEquals(0.5, km!!, 0.01)
    }

    @Test
    fun `总里程倒退时重设基线 不出现负数`() {
        TripMeter.onTick(12_480, 0f, 1_000L)
        TripMeter.onTick(12_500, 0f, 2_000L)
        // 仪表复位到 0（换表），随后又从 100 开始
        val km = TripMeter.onTick(100, 0f, 3_000L)
        assertEquals(0.0, km!!, 0.001)
    }
}
