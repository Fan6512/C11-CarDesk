package com.cardesk.launcher.vehicle.powertrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowertrainDetectorTest {

    @Test
    fun `fuel percent 54 even with oil 0 is reev`() {
        val ev = PowertrainEvidence.of(fuelPercent = 54, avgOilL100 = 0.0f, socPercent = 61, rangeEvKm = 200)
        val d = PowertrainDetector.decideLocal(ev, 1000L)
        assertEquals(PowertrainType.REEV, d.type)
        assertEquals(PowertrainSource.LOCAL_AUTO, d.source)
        assertTrue(d.evidenceSummary.contains("油量=54%"))
    }

    @Test
    fun `only avg oil zero with ev range is reev`() {
        val ev = PowertrainEvidence.of(avgOilL100 = 0.0f, rangeEvKm = 180, socPercent = 70)
        val d = PowertrainDetector.decideLocal(ev, 1000L)
        assertEquals(PowertrainType.REEV, d.type)
    }

    @Test
    fun `only avg oil zero without baseline is unknown`() {
        val ev = PowertrainEvidence.of(avgOilL100 = 0.0f)
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideLocal(ev, 1L).type)
    }

    @Test
    fun `isolated strCar1609 zero is unknown not bev`() {
        val ev = PowertrainEvidence.of(powerMode = 0, socPercent = 65)
        val d = PowertrainDetector.decideLocal(ev, 1L)
        assertEquals(PowertrainType.UNKNOWN, d.type)
        assertTrue(d.reason.contains("孤立弱证据"))
    }

    @Test
    fun `clean full window with healthy soc or range is bev`() {
        val ev = PowertrainEvidence.of(socPercent = 61, rangeEvKm = 350)
        assertEquals(PowertrainType.BEV, PowertrainDetector.decideLocal(ev, 1L).type)
        val rangeOnly = PowertrainEvidence.of(rangeEvKm = 350)
        assertEquals(PowertrainType.BEV, PowertrainDetector.decideLocal(rangeOnly, 1L).type)
    }

    @Test
    fun `empty silent window is unknown never bev`() {
        val acc = PowertrainEvidence.Accumulator()
        acc.addSample()
        val d = PowertrainDetector.decideLocal(acc.build(), 1L)
        assertEquals(PowertrainType.UNKNOWN, d.type)
    }

    @Test
    fun `accumulator accumulates evidence across window samples`() {
        val acc = PowertrainEvidence.Accumulator()
        repeat(10) { acc.addSample(socPercent = 50, rangeEvKm = 300, powerMode = 0) }
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideLocal(acc.build(), 1L).type)
        // 中间某一帧出现了油耗字段（哪怕后续帧没抓到）也算出现过
        acc.addSample(avgOilL100 = 0.0f)
        assertEquals(PowertrainType.REEV, PowertrainDetector.decideLocal(acc.build(), 1L).type)
    }

    @Test
    fun `out of range weak values do not count`() {
        val ev = PowertrainEvidence.of(powerMode = 9, forceCharge = 5, socPercent = 60)
        assertEquals(PowertrainType.BEV, PowertrainDetector.decideLocal(ev, 1L).type)
    }

    @Test
    fun `manual decision is never overwritten by background auto`() {
        val store = PowertrainStore(MemoryKv())
        store.setManual(PowertrainType.BEV, 10L)
        val autoReev = PowertrainDetector.decideLocal(PowertrainEvidence.of(fuelPercent = 80), 20L)
        val after = store.applyAuto(autoReev, userInitiated = false)
        assertEquals(PowertrainType.BEV, after.type)
        assertEquals(PowertrainSource.MANUAL, after.source)

        // 用户主动点重新识别且结果明确 → 允许覆盖
        val user = store.applyAuto(autoReev, userInitiated = true)
        assertEquals(PowertrainType.REEV, user.type)
        assertEquals(PowertrainSource.LOCAL_AUTO, user.source)
    }

    @Test
    fun `in flight explicit auto cannot overwrite newer manual or reset`() {
        val store = PowertrainStore(MemoryKv())
        val revision = store.revision()
        store.setManual(PowertrainType.BEV, 10L)
        val reev = PowertrainDetector.decideLocal(PowertrainEvidence.of(fuelPercent = 80), 20L)
        assertEquals(PowertrainSource.MANUAL, store.applyAuto(reev, true, revision).source)
        val secondRevision = store.revision()
        store.resetToUnknown(30L)
        assertEquals(PowertrainType.UNKNOWN, store.applyAuto(reev, true, secondRevision).type)
    }

    @Test
    fun `unknown result never overwrites existing known state`() {
        val store = PowertrainStore(MemoryKv())
        store.applyAuto(PowertrainDetector.decideLocal(PowertrainEvidence.of(fuelPercent = 40), 10L), false)
        val unknown = PowertrainDetector.decideLocal(PowertrainEvidence(), 20L)
        assertFalse(unknown.isDecisive)
        val after = store.applyAuto(unknown, userInitiated = true)
        assertEquals(PowertrainType.REEV, after.type)
    }

    @Test
    fun `local auto cannot overwrite higher priority cloud auto in background`() {
        val store = PowertrainStore(MemoryKv())
        val cloud = PowertrainDetector.decideFromCloudRaw(mapOf("3235" to "55"), 10L)
        store.applyAuto(cloud, userInitiated = true)
        val localBev = PowertrainDetector.decideLocal(PowertrainEvidence.of(socPercent = 50), 20L)
        val after = store.applyAuto(localBev, userInitiated = false)
        assertEquals(PowertrainType.REEV, after.type)
        assertEquals(PowertrainSource.CLOUD_AUTO, after.source)
    }

    @Test
    fun `cloud raw keys ignore reverse inferred fuel and handle failure`() {
        // 有 3235 判增程
        val reev = PowertrainDetector.decideFromCloudRaw(mapOf("3235" to "0", "3257" to "200"), 1L)
        assertEquals(PowertrainType.REEV, reev.type)
        assertEquals(PowertrainSource.CLOUD_AUTO, reev.source)
        // 只有 3259 也判增程
        assertEquals(PowertrainType.REEV, PowertrainDetector.decideFromCloudRaw(mapOf("3259" to "310"), 1L).type)
        // 无燃油 key 有 3260 判纯电
        val bev = PowertrainDetector.decideFromCloudRaw(mapOf("1204" to "61", "3260" to "380"), 1L)
        assertEquals(PowertrainType.BEV, bev.type)
        // 空 map 或网络失败绝不判纯电
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideFromCloudRaw(emptyMap(), 1L).type)
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideFromCloudRaw(null, 1L).type)
        // 3235 非法值且无纯电续航 → UNKNOWN
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideFromCloudRaw(mapOf("3235" to "-1"), 1L).type)
    }

    @Test
    fun `store persists across instances`() {
        val kv = MemoryKv()
        PowertrainStore(kv).setManual(PowertrainType.REEV, 123L)
        val reloaded = PowertrainStore(kv).current()
        assertEquals(PowertrainType.REEV, reloaded.type)
        assertEquals(PowertrainSource.MANUAL, reloaded.source)
        assertEquals(123L, reloaded.decidedAtMs)
    }

    @Test
    fun `capabilities matrix matches spec`() {
        val bev = PowertrainCapabilities.forType(PowertrainType.BEV)
        assertFalse(bev.showFuelPercent)
        assertFalse(bev.showAvgOil)
        assertFalse(bev.allowEnergyModeWrite)
        assertFalse(bev.showIss)
        assertFalse(bev.issBackgroundAllowed)
        assertTrue(bev.showPureElectricRange)
        assertTrue(bev.allowCommonVehicleFeatures)
        assertTrue(bev.allowDriveModeWrite)

        val reev = PowertrainCapabilities.forType(PowertrainType.REEV)
        assertTrue(reev.showFuelPercent)
        assertTrue(reev.allowEnergyModeWrite)
        assertTrue(reev.issBackgroundAllowed)
        assertTrue(reev.canEnableForceCharge(1))
        assertFalse(reev.canEnableForceCharge(0))
        assertFalse(reev.canEnableForceCharge(null))

        val unk = PowertrainCapabilities.forType(PowertrainType.UNKNOWN)
        assertFalse(unk.showFuelPercent)
        assertFalse(unk.allowEnergyModeWrite)
        assertFalse(unk.issBackgroundAllowed)
        assertFalse(unk.allowDriveModeWrite)
        assertTrue(unk.allowCommonVehicleFeatures)
    }

    @Test
    fun `few sample ticks local window is unknown not bev`() {
        val ev = PowertrainEvidence.of(socPercent = 61, rangeEvKm = 350, sampleTicks = PowertrainDetector.MIN_BEV_TICKS - 1)
        val d = PowertrainDetector.decideLocal(ev, 1L)
        assertEquals(PowertrainType.UNKNOWN, d.type)
        assertTrue(d.reason.contains("采样拍数不足"))

        val acc = PowertrainEvidence.Accumulator()
        repeat(PowertrainDetector.MIN_BEV_TICKS - 1) { acc.addSample(socPercent = 61, rangeEvKm = 350) }
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.decideLocal(acc.build(), 1L).type)
    }

    @Test
    fun `accumulator full window with healthy baseline is bev`() {
        val acc = PowertrainEvidence.Accumulator()
        repeat(PowertrainDetector.MIN_BEV_TICKS + 4) { acc.addSample(socPercent = 61, rangeEvKm = 350) }
        assertEquals(PowertrainType.BEV, PowertrainDetector.decideLocal(acc.build(), 1L).type)
    }

    @Test
    fun `cloud raw fuel evidence vetoes local bev`() {
        val localBev = PowertrainDetector.decideLocal(PowertrainEvidence.of(socPercent = 61, rangeEvKm = 350), 1L)
        assertEquals(PowertrainType.BEV, localBev.type)

        val vetoByPct = PowertrainDetector.crossCheckBevWithCloud(localBev, mapOf("3235" to "55"))
        assertEquals(PowertrainType.UNKNOWN, vetoByPct.type)
        assertTrue(vetoByPct.reason.contains("疑似增程"))
        assertTrue(vetoByPct.evidenceSummary.contains("3235/3256/3259"))

        val vetoByKm = PowertrainDetector.crossCheckBevWithCloud(localBev, mapOf("3259" to "310"))
        assertEquals(PowertrainType.UNKNOWN, vetoByKm.type)
        // 无效燃油值（-1）不应否决 BEV
        val invalidFuel = PowertrainDetector.crossCheckBevWithCloud(localBev, mapOf("3235" to "-1", "3260" to "380"))
        assertEquals(PowertrainType.BEV, invalidFuel.type)
    }

    @Test
    fun `cloud raw confirms bev or empty keeps local bev`() {
        val localBev = PowertrainDetector.decideLocal(PowertrainEvidence.of(socPercent = 61, rangeEvKm = 350), 1L)
        val confirmed = PowertrainDetector.crossCheckBevWithCloud(localBev, mapOf("3260" to "380"))
        assertEquals(PowertrainType.BEV, confirmed.type)
        assertTrue(confirmed.evidenceSummary.contains("交叉确认"))

        assertEquals(PowertrainType.BEV, PowertrainDetector.crossCheckBevWithCloud(localBev, emptyMap()).type)
        assertEquals(PowertrainType.BEV, PowertrainDetector.crossCheckBevWithCloud(localBev, null).type)
        assertEquals(PowertrainType.BEV, PowertrainDetector.crossCheckBevWithCloud(localBev, mapOf("1204" to "61")).type)
    }

    @Test
    fun `cloud cross check never alters reev or unknown decisions`() {
        val localReev = PowertrainDetector.decideLocal(PowertrainEvidence.of(fuelPercent = 54), 1L)
        assertEquals(PowertrainType.REEV, PowertrainDetector.crossCheckBevWithCloud(localReev, mapOf("3260" to "380")).type)

        val localUnknown = PowertrainDetector.decideLocal(PowertrainEvidence(), 1L)
        assertEquals(PowertrainType.UNKNOWN, PowertrainDetector.crossCheckBevWithCloud(localUnknown, mapOf("3235" to "55")).type)
    }

    private class MemoryKv : PowertrainStore.KeyValue {
        private val s = HashMap<String, String>()
        private val l = HashMap<String, Long>()
        override fun getString(key: String, def: String): String = s[key] ?: def
        override fun putString(key: String, value: String) { s[key] = value }
        override fun getLong(key: String, def: Long): Long = l[key] ?: def
        override fun putLong(key: String, value: Long) { l[key] = value }
    }
}
