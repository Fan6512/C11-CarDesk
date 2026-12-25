package com.cardesk.launcher.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BlindSourcePlan] 纯 JVM 单测：C11 固件指纹判定、后端选择、端口/侧别映射、属性计划与还原清单。
 */
class BlindSourcePlanTest {

    private val fp955 = "qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05190955:user/test-keys"
    private val fp955NoBuildId = "qti/msmnile_gvmq/msmnile_gvmq:9/05190955:user/test-keys"
    private val fpOther = "qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05190839:user/test-keys"

    private fun c11(fingerprint: String, sdk: Int = 28, abis: List<String> = listOf("arm64-v8a")) =
        BlindSourcePlan.DeviceInfo(sdk, fingerprint, abis)

    @Test
    fun `build segment extracts last path segment before user suffix`() {
        assertEquals("05190955", BlindSourcePlan.buildSegment(fp955))
        assertEquals("05190955", BlindSourcePlan.buildSegment(fp955NoBuildId))
        assertEquals("05190839", BlindSourcePlan.buildSegment(fpOther))
        assertNull(BlindSourcePlan.buildSegment("qti/msmnile_gvmq/msmnile_gvmq:11/abc:user/test-keys"))
        assertNull(BlindSourcePlan.buildSegment(""))
        assertNull(BlindSourcePlan.buildSegment("qti/msmnile_gvmq/msmnile_gvmq:9/"))
    }

    @Test
    fun `legacy candidate requires android 9 arm64 and msmnile fingerprint`() {
        assertTrue(BlindSourcePlan.isLegacyCandidate(c11(fp955)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955, sdk = 30)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955, abis = listOf("armeabi-v7a"))))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11("qti/msmnile_gvmq/msmnile_gvmq:11/RQ3A.211001.001/2579:user/test-keys")))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11("qti/gen5_gvm/gen5_gvm:16/BP2A.250605.031.A3/3153:user/dev-keys")))
    }

    @Test
    fun `ring firmware is detected only for build 05190955`() {
        assertTrue(BlindSourcePlan.isRingFirmware(c11(fp955)))
        assertTrue(BlindSourcePlan.isRingFirmware(c11(fp955NoBuildId)))
        assertFalse(BlindSourcePlan.isRingFirmware(c11(fpOther)))
    }

    @Test
    fun `auto on 955 firmware selects read only ring plan`() {
        val plan = BlindSourcePlan.resolve(c11(fp955))
        assertTrue(plan.supported)
        assertEquals(BlindSourcePlan.Backend.C11_READ_ONLY_RING, plan.backend)
        assertEquals(BlindSourcePlan.SourceKind.C11_FOUR_IN_ONE, plan.kind)
        assertTrue(plan.requiresLocalAdb)
        assertTrue(plan.requiresFirmwareIdentity)
        assertFalse(plan.requiresVpn)
        assertTrue(plan.listenPorts.isEmpty())
        assertTrue(plan.encoderProps.isEmpty())
        assertTrue(plan.restoreProps.isEmpty())
        assertNull(plan.leftPort)
        assertNull(plan.rightPort)
        assertEquals("", plan.reason)
    }

    @Test
    fun `auto on other android 9 build selects legacy push sides with props and ports`() {
        val plan = BlindSourcePlan.resolve(c11(fpOther))
        assertTrue(plan.supported)
        assertEquals(BlindSourcePlan.Backend.LEGACY_PUSH_SIDES, plan.backend)
        assertEquals(BlindSourcePlan.SourceKind.PHYSICAL_SIDES, plan.kind)
        assertTrue(plan.requiresVpn)
        assertTrue(plan.requiresLocalAdb)
        assertFalse(plan.requiresFirmwareIdentity)
        assertEquals(listOf(8080, 8081, 8082, 8083, 8084, 8085, 8086), plan.listenPorts)
        assertEquals(8083, plan.leftPort)
        assertEquals(8082, plan.rightPort)
        assertTrue(plan.encoderProps.contains(BlindSourcePlan.PROP_CAMSPUSH to "1"))
        assertTrue(plan.encoderProps.contains(BlindSourcePlan.PROP_ENCODER_LEFT to "1"))
        assertTrue(plan.encoderProps.contains(BlindSourcePlan.PROP_ENCODER_RIGHT to "1"))
        BlindSourcePlan.OTHER_ENCODER_PROPS.forEach { prop ->
            assertTrue(plan.encoderProps.contains(prop to "0"))
        }
        // 还原清单：属性名集合与启用清单完全一致，值全为 0
        assertEquals(plan.encoderProps.map { it.first }, plan.restoreProps.map { it.first })
        assertTrue(plan.restoreProps.all { it.second == "0" })
    }

    @Test
    fun `ring firmware refuses physical sides and non ring firmware refuses ring`() {
        val refusedSides = BlindSourcePlan.resolve(c11(fp955), BlindSourcePlan.SourceKind.PHYSICAL_SIDES)
        assertFalse(refusedSides.supported)
        assertEquals(BlindSourcePlan.Backend.UNSUPPORTED, refusedSides.backend)
        assertTrue(refusedSides.reason.contains("原车 360"))

        val refusedRing = BlindSourcePlan.resolve(c11(fpOther), BlindSourcePlan.SourceKind.C11_FOUR_IN_ONE)
        assertFalse(refusedRing.supported)
        assertTrue(refusedRing.reason.contains("05190955"))
    }

    @Test
    fun `ring can be disabled by setting and then 955 firmware reports unsupported`() {
        val plan = BlindSourcePlan.resolve(c11(fp955), ringEnabled = false)
        assertFalse(plan.supported)
        assertEquals(BlindSourcePlan.Backend.UNSUPPORTED, plan.backend)
        assertTrue(plan.reason.contains("关闭"))
    }

    @Test
    fun `unported sources and other devices are unsupported with chinese reason`() {
        listOf(BlindSourcePlan.SourceKind.ORIGINAL_HD, BlindSourcePlan.SourceKind.FOUR_IN_ONE).forEach { kind ->
            val plan = BlindSourcePlan.resolve(c11(fpOther), kind)
            assertFalse(plan.supported)
            assertTrue(plan.reason.contains("暂未移植"))
        }
        val c10 = BlindSourcePlan.resolve(
            BlindSourcePlan.DeviceInfo(30, "qti/msmnile_gvmq/msmnile_gvmq:11/RQ3A.211001.001/2579:user/test-keys", listOf("arm64-v8a")),
        )
        assertFalse(c10.supported)
        assertTrue(c10.reason.contains("不在已移植的取流后端内"))
        assertTrue(c10.reason.contains("SDK 30"))
    }

    @Test
    fun `port camera and side mappings match captured behaviour`() {
        assertEquals(2, BlindSourcePlan.cameraForPort(8080))
        assertEquals(0, BlindSourcePlan.cameraForPort(8081))
        assertEquals(3, BlindSourcePlan.cameraForPort(8082))
        assertEquals(1, BlindSourcePlan.cameraForPort(8083))
        assertEquals(-1, BlindSourcePlan.cameraForPort(9999))

        assertEquals(BlindSourcePlan.SIDE_LEFT, BlindSourcePlan.sideForCamera(BlindSourcePlan.CAMERA_LEFT))
        assertEquals(BlindSourcePlan.SIDE_RIGHT, BlindSourcePlan.sideForCamera(BlindSourcePlan.CAMERA_RIGHT))
        assertNull(BlindSourcePlan.sideForCamera(0))
        assertNull(BlindSourcePlan.sideForCamera(2))

        assertEquals(8083, BlindSourcePlan.portForSide(BlindSourcePlan.SIDE_LEFT))
        assertEquals(8082, BlindSourcePlan.portForSide(BlindSourcePlan.SIDE_RIGHT))
        assertNull(BlindSourcePlan.portForSide(2))

        assertEquals(BlindSourcePlan.CAMERA_LEFT, BlindSourcePlan.cameraForSide(BlindSourcePlan.SIDE_LEFT))
        assertEquals(BlindSourcePlan.CAMERA_RIGHT, BlindSourcePlan.cameraForSide(BlindSourcePlan.SIDE_RIGHT))
        assertNull(BlindSourcePlan.cameraForSide(-1))

        // 左右端口与摄像头编号必须自洽：8083 → 1 → 左；8082 → 3 → 右
        assertEquals(BlindSourcePlan.SIDE_LEFT, BlindSourcePlan.sideForCamera(BlindSourcePlan.cameraForPort(8083)))
        assertEquals(BlindSourcePlan.SIDE_RIGHT, BlindSourcePlan.sideForCamera(BlindSourcePlan.cameraForPort(8082)))
    }
}
