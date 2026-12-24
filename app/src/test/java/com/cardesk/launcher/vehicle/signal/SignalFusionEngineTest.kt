package com.cardesk.launcher.vehicle.signal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalFusionEngineTest {

    @Test
    fun `fresh local SOC 61 beats cloud 62`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        e.offer(SignalKey.SOC_PERCENT, 61, SignalOrigin.LOCAL_LOG, now - 1_000)
        e.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.CLOUD, now - 30_000)
        val out = e.resolveInt(SignalKey.SOC_PERCENT, now)!!
        assertEquals(61, out.value)
        assertTrue(out.source.isLocal)
    }

    @Test
    fun `stale or null local SOC falls back to fresh cloud and recovers`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        e.offer(SignalKey.SOC_PERCENT, 60, SignalOrigin.LOCAL_LOG, now - 60_000) // 60s 前，已过期
        e.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.CLOUD, now - 10_000)
        val cloudOut = e.resolveInt(SignalKey.SOC_PERCENT, now)!!
        assertEquals(62, cloudOut.value)
        assertEquals(SignalOrigin.CLOUD, cloudOut.source)

        // 本地恢复：立刻切回本地
        e.offer(SignalKey.SOC_PERCENT, 61, SignalOrigin.LOCAL_LOG, now)
        val backLocal = e.resolveInt(SignalKey.SOC_PERCENT, now)!!
        assertEquals(61, backLocal.value)
        assertEquals(SignalOrigin.LOCAL_LOG, backLocal.source)
    }

    @Test
    fun `fresh cloud value does not pull back fresh local SOC when cloud refreshes later`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        e.offer(SignalKey.SOC_PERCENT, 61, SignalOrigin.LOCAL_LOG, now - 1_000)
        // 云端刚拉到（时间戳现在）但数值还是旧 62 —— 本地 61 依然胜出
        e.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.CLOUD, now)
        assertEquals(61, e.resolveInt(SignalKey.SOC_PERCENT, now)!!.value)
    }

    @Test
    fun `invalid cloud minus one or out of range rejected`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        assertFalse(e.offer(SignalKey.SOC_PERCENT, -1, SignalOrigin.CLOUD, now))
        assertFalse(e.offer(SignalKey.SOC_PERCENT, 150, SignalOrigin.CLOUD, now))
        assertFalse(e.offer(SignalKey.SOC_PERCENT, null, SignalOrigin.CLOUD, now))
        assertNull(e.resolve(SignalKey.SOC_PERCENT, now))
    }

    @Test
    fun `stale ancient cloud cache is not used`() {
        val e = SignalFusionEngine(cloudMaxAgeMs = 5 * 60_000L)
        val now = 10_000_000L
        e.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.CLOUD, now - 60 * 60_000L) // 1 小时前缓存
        assertNull(e.resolve(SignalKey.SOC_PERCENT, now))
    }

    @Test
    fun `P0 base beats local supplement and newer local beats older high tier`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        e.offer(SignalKey.SOC_PERCENT, 60, SignalOrigin.LOCAL_LOG, now - 2_000)
        e.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.PRIVILEGE_LIVE, now - 3_000)
        assertEquals(62, e.resolveInt(SignalKey.SOC_PERCENT, now)!!.value)
        // 底座实时超过 15s 过期后，落到本地日志
        val later = now + 13_000
        assertEquals(SignalOrigin.LOCAL_LOG, e.resolveInt(SignalKey.SOC_PERCENT, later)!!.source)
    }

    @Test
    fun `out of order same source write ignored`() {
        val e = SignalFusionEngine()
        assertTrue(e.offer(SignalKey.RANGE_EV_KM, 380, SignalOrigin.LOCAL_LOG, 2_000))
        assertFalse(e.offer(SignalKey.RANGE_EV_KM, 390, SignalOrigin.LOCAL_LOG, 1_500))
        assertEquals(380, e.resolveInt(SignalKey.RANGE_EV_KM, 2_100)!!.value)
    }

    @Test
    fun `slow variable TTL allows 60s age while normal signal 15s expires`() {
        val e = SignalFusionEngine()
        val now = 1_000_000L
        e.offer(SignalKey.RANGE_EV_KM, 350, SignalOrigin.LOCAL_LOG, now - 30_000)
        e.offer(SignalKey.SPEED_KMH, 40, SignalOrigin.LOCAL_LOG, now - 30_000)
        assertEquals(350, e.resolveInt(SignalKey.RANGE_EV_KM, now)!!.value)
        assertNull(e.resolve(SignalKey.SPEED_KMH, now))
    }

    @Test
    fun `far future local timestamp is not treated as fresh`() {
        val now = 1_000_000L
        // 超出时钟倾斜容忍（10s）的未来时间戳不得被当作新鲜本地值
        val farFuture = SignalFusionEngine()
        farFuture.offer(SignalKey.SOC_PERCENT, 61, SignalOrigin.LOCAL_LOG, now + 60_000)
        assertNull(farFuture.resolveInt(SignalKey.SOC_PERCENT, now))

        // 小范围倾斜（5s 内）仍接受
        val smallSkew = SignalFusionEngine()
        smallSkew.offer(SignalKey.SOC_PERCENT, 62, SignalOrigin.LOCAL_LOG, now + 5_000)
        assertEquals(62, smallSkew.resolveInt(SignalKey.SOC_PERCENT, now)!!.value)
    }
}
