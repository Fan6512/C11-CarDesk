package com.cardesk.launcher.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FisheyeProjection] 纯 JVM 单测：锁定 960×768 鱼眼模型常数与投影方向，防止移植到 GLSL 时抄错。
 */
class FisheyeProjectionTest {

    private val eps = 1e-6

    @Test
    fun `optical center maps to source center`() {
        val center = FisheyeProjection.projectNdc(0.0, 0.0)
        assertEquals(480.0, center.u, eps)
        assertEquals(384.0, center.v, eps)
        assertFalse(center.clamped)

        // 屏幕 UV 中心同样落到主点
        val screenCenter = FisheyeProjection.projectScreen(0.5, 0.5)
        assertEquals(480.0, screenCenter.u, eps)
        assertEquals(384.0, screenCenter.v, eps)
    }

    @Test
    fun `projection is monotonic and symmetric around center`() {
        val right = FisheyeProjection.projectNdc(0.5, 0.0)
        val left = FisheyeProjection.projectNdc(-0.5, 0.0)
        val down = FisheyeProjection.projectNdc(0.0, 0.5)

        assertTrue(right.u > 480.0)
        // 水平方向 ndcY = 0 → 落在主点纵坐标 CENTER_Y = 384 上
        assertEquals(FisheyeProjection.CENTER_Y, right.v, eps)
        assertEquals(960.0 - right.u, left.u, 1e-9)
        assertEquals(FisheyeProjection.CENTER_Y, left.v, eps)
        assertTrue(down.v > 384.0)
        // 垂直方向 ndcX = 0 → 落在主点横坐标 CENTER_X = 480 上
        assertEquals(FisheyeProjection.CENTER_X, down.u, eps)

        // 越靠外半径越大
        val near = FisheyeProjection.projectNdc(0.2, 0.0)
        val far = FisheyeProjection.projectNdc(0.8, 0.0)
        assertTrue(far.u - 480.0 > near.u - 480.0)
    }

    @Test
    fun `radius formula matches focal and radial constants at theta limit`() {
        // r = 276.060726575157 * (1.727876 - 0.026521051631816894 * 1.727876^3) ≈ 439.23 px
        val r = FisheyeProjection.radiusPx(FisheyeProjection.THETA_LIMIT_RAD)
        assertEquals(439.23, r, 0.5)
        // 小角度下近似焦距 * 角度
        assertEquals(FisheyeProjection.FOCAL_PX * 0.01, FisheyeProjection.radiusPx(0.01), 0.05)
        assertEquals(0.0, FisheyeProjection.radiusPx(0.0), eps)
    }

    @Test
    fun `corner of unit aspect maps inside clamped range`() {
        val corner = FisheyeProjection.projectNdc(1.0, 1.0)
        // 解析估算：(689.9, 593.9)
        assertEquals(689.9, corner.u, 1.0)
        assertEquals(593.9, corner.v, 1.0)
        assertFalse(corner.clamped)
        assertTrue(corner.u in FisheyeProjection.CLAMP_MIN..FisheyeProjection.CLAMP_MAX_U)
        assertTrue(corner.v in FisheyeProjection.CLAMP_MIN..FisheyeProjection.CLAMP_MAX_V)
    }

    @Test
    fun `extreme aspect clamps to source sampling range`() {
        // 极窄宽高比把纵向光线推到裁剪边界之外
        val clamped = FisheyeProjection.projectNdc(0.0, 1.0, zoom = 1.0, aspect = 0.1)
        assertTrue(clamped.clamped)
        assertEquals(FisheyeProjection.CLAMP_MAX_V, clamped.v, eps)
    }

    @Test
    fun `zoom scales the field of view inversely`() {
        val normal = FisheyeProjection.projectNdc(0.5, 0.0, zoom = 1.0)
        val zoomed = FisheyeProjection.projectNdc(0.5, 0.0, zoom = 2.0)
        val zoomedInHalf = FisheyeProjection.projectNdc(0.25, 0.0, zoom = 1.0)
        // zoom=2 时的 0.5 等价于 zoom=1 时的 0.25
        assertEquals(zoomedInHalf.u, zoomed.u, 1e-9)
        assertTrue(zoomed.u < normal.u)
    }

    @Test
    fun `validated projection rejects unknown or mismatched calibration and nonfinite arguments`() {
        assertNull(FisheyeProjection.projectVerifiedScreen(960, 768, false, 0.5, 0.5, 1.0, 1.0))
        assertNull(FisheyeProjection.projectVerifiedScreen(1280, 960, true, 0.5, 0.5, 1.0, 1.0))
        assertNull(FisheyeProjection.projectVerifiedScreen(960, 768, true, Double.NaN, 0.5, 1.0, 1.0))
        assertNull(FisheyeProjection.projectVerifiedScreen(960, 768, true, 1.0, 1.0, Double.MIN_VALUE, 1.0))
        assertNull(FisheyeProjection.projectVerifiedScreen(960, 768, true, 0.5, 0.5, 1.0, 0.0))
        val center = FisheyeProjection.projectVerifiedScreen(960, 768, true, 0.5, 0.5, 1.0, 1.0)!!
        assertEquals(480.0, center.u, eps)
        assertEquals(384.0, center.v, eps)
    }

    @Test
    fun `mirror flips horizontal screen coordinate`() {
        assertEquals(0.0, FisheyeProjection.mirrorU(1.0), eps)
        assertEquals(1.0, FisheyeProjection.mirrorU(0.0), eps)
        assertEquals(0.25, FisheyeProjection.mirrorU(0.75), eps)
    }
}
