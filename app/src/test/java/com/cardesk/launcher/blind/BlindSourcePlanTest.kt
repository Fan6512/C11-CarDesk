package com.cardesk.launcher.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BlindSourcePlan] 纯 JVM 单测：C11 固件指纹判定、后端选择、端口/侧别映射、权限候选非就绪。
 */
class BlindSourcePlanTest {

    private val fp955 = "qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05190955:user/test-keys"
    private val fp955NoBuildId = "qti/msmnile_gvmq/msmnile_gvmq:9/05190955:user/test-keys"
    // Synthetic other C11 version, not evidence of a real supported build.
    private val fpOther = "qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05191111:user/test-keys"
    // Shared build observed on owner C11 BEV, not a unique vehicle identity.
    private val fp839 = "qti/msmnile_gvmq/msmnile_gvmq:9/PQ1A.190105.004/05190839:user/test-keys"

    private fun c11(fingerprint: String, sdk: Int = 28, abis: List<String> = listOf("arm64-v8a")) =
        BlindSourcePlan.DeviceInfo(sdk, fingerprint, abis, confirmedC11 = true)

    @Test
    fun `build segment extracts last path segment before user suffix`() {
        assertEquals("05190955", BlindSourcePlan.buildSegment(fp955))
        assertNull(BlindSourcePlan.buildSegment(fp955NoBuildId))
        assertEquals("05191111", BlindSourcePlan.buildSegment(fpOther))
        assertNull(BlindSourcePlan.buildSegment("qti/msmnile_gvmq/msmnile_gvmq:11/abc:user/test-keys"))
        assertNull(BlindSourcePlan.buildSegment(""))
        assertNull(BlindSourcePlan.buildSegment("qti/msmnile_gvmq/msmnile_gvmq:9/"))
    }

    @Test
    fun `legacy candidate requires android 9 arm64 and msmnile fingerprint`() {
        assertTrue(BlindSourcePlan.isLegacyCandidate(c11(fp955)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955NoBuildId)))
        assertTrue(BlindSourcePlan.isLegacyCandidate(c11(fp839)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp839).copy(confirmedC11 = false)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955).copy(confirmedC11 = false)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955, sdk = 30)))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11(fp955, abis = listOf("armeabi-v7a"))))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11("qti/msmnile_gvmq/msmnile_gvmq:11/RQ3A.211001.001/2579:user/test-keys")))
        assertFalse(BlindSourcePlan.isLegacyCandidate(c11("qti/gen5_gvm/gen5_gvm:16/BP2A.250605.031.A3/3153:user/dev-keys")))
    }

    @Test
    fun `ring firmware is detected only for build 05190955`() {
        assertTrue(BlindSourcePlan.isRingFirmware(c11(fp955)))
        assertFalse(BlindSourcePlan.isRingFirmware(c11(fp955NoBuildId)))
        assertFalse(BlindSourcePlan.isRingFirmware(c11(fpOther)))
    }

    @Test
    fun `auto on 955 firmware selects only a not ready ring candidate`() {
        val plan = BlindSourcePlan.resolve(c11(fp955), ringEnabled = true)
        assertTrue(plan.matched)
        assertFalse(plan.ready)
        assertEquals(BlindSourcePlan.Backend.C11_READ_ONLY_RING, plan.backend)
        assertEquals(BlindSourcePlan.SourceKind.C11_FOUR_IN_ONE, plan.kind)
        assertTrue(plan.needsAuthorizedOemSource)
        assertFalse(plan.needsVpnReview)
        assertTrue(plan.reason.contains("不可启动"))
        assertTrue(BlindSourcePlan.resolve(c11(fp955)).matched)
        assertFalse(BlindSourcePlan.resolve(c11(fp955)).ready)
    }

    @Test
    fun `other confirmed C11 build selects only legacy protocol candidate`() {
        val plan = BlindSourcePlan.resolve(c11(fpOther))
        assertTrue(plan.matched)
        assertFalse(plan.ready)
        assertEquals(BlindSourcePlan.Backend.LEGACY_PUSH_SIDES, plan.backend)
        assertEquals(BlindSourcePlan.SourceKind.PHYSICAL_SIDES, plan.kind)
        assertTrue(plan.needsVpnReview)
        assertTrue(plan.needsAuthorizedOemSource)
        assertFalse(BlindSourcePlan.resolve(c11(fp839).copy(confirmedC11 = false)).matched)
        assertFalse(BlindSourcePlan.resolve(c11(fp955NoBuildId)).matched)
        assertFalse(BlindSourcePlan.resolve(c11(fpOther).copy(confirmedC11 = false)).matched)
    }

    @Test
    fun `ring firmware refuses physical sides and non ring firmware refuses ring`() {
        val refusedSides = BlindSourcePlan.resolve(c11(fp955), BlindSourcePlan.SourceKind.PHYSICAL_SIDES)
        assertFalse(refusedSides.matched)
        assertEquals(BlindSourcePlan.Backend.UNSUPPORTED, refusedSides.backend)
        assertTrue(refusedSides.reason.contains("原车 360"))

        val refusedRing = BlindSourcePlan.resolve(c11(fpOther), BlindSourcePlan.SourceKind.C11_FOUR_IN_ONE)
        assertFalse(refusedRing.matched)
        assertTrue(refusedRing.reason.contains("05190955"))
    }

    @Test
    fun `ring can be disabled by setting and then 955 firmware reports unsupported`() {
        val plan = BlindSourcePlan.resolve(c11(fp955), ringEnabled = false)
        assertFalse(plan.matched)
        assertEquals(BlindSourcePlan.Backend.UNSUPPORTED, plan.backend)
        assertTrue(plan.reason.contains("关闭"))
    }

    @Test
    fun `unported sources and other devices are unsupported with chinese reason`() {
        listOf(BlindSourcePlan.SourceKind.ORIGINAL_HD, BlindSourcePlan.SourceKind.FOUR_IN_ONE).forEach { kind ->
            val plan = BlindSourcePlan.resolve(c11(fpOther), kind)
            assertFalse(plan.matched)
            assertTrue(plan.reason.contains("暂未移植"))
        }
        val c10 = BlindSourcePlan.resolve(
            BlindSourcePlan.DeviceInfo(30, "qti/msmnile_gvmq/msmnile_gvmq:11/RQ3A.211001.001/2579:user/test-keys", listOf("arm64-v8a")),
        )
        assertFalse(c10.matched)
        assertTrue(c10.reason.contains("车型或版本未核实"))
    }

    @Test
    fun `public build observation distinguishes both original C11 route candidates without confirming identity`() {
        val arm = listOf("arm64-v8a")
        val ring = BlindSourcePlan.observeFirmware(28, fp955, "05190955", arm)
        val sides = BlindSourcePlan.observeFirmware(28, fpOther, "05191111", arm)
        assertEquals(BlindSourcePlan.FirmwareObservation.RING_CANDIDATE, ring)
        assertEquals(BlindSourcePlan.FirmwareObservation.SIDES_CANDIDATE, sides)
        assertTrue(ring.label.contains("车型待核实")); assertTrue(sides.label.contains("车型待核实"))
        assertFalse(BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(28, fp955, arm)).matched)
        assertFalse(BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(28, fpOther, arm)).matched)
        assertFalse(BlindSourcePlan.resolve(c11(fp955)).ready)
        assertFalse(BlindSourcePlan.resolve(c11(fpOther)).ready)
    }

    @Test
    fun `public observation rejects incomplete conflicting and other architecture builds`() {
        val arm = listOf("arm64-v8a")
        val unknown = BlindSourcePlan.FirmwareObservation.UNKNOWN
        for (fp in listOf(null, "", fp955NoBuildId, fp839, fp955 + "\n", "x".repeat(257))) {
            assertEquals(unknown, BlindSourcePlan.observeFirmware(28, fp, "05190955", arm))
        }
        assertEquals(unknown, BlindSourcePlan.observeFirmware(28, fp839, "05190955", arm))
        for (incremental in listOf(null, "", "unknown", "05191111")) {
            assertEquals(unknown, BlindSourcePlan.observeFirmware(28, fp955, incremental, arm))
        }
        assertEquals(unknown, BlindSourcePlan.observeFirmware(30, fp955, "05190955", arm))
        assertEquals(unknown, BlindSourcePlan.observeFirmware(28, fp955, "05190955", listOf("x86_64")))
        assertEquals(unknown, BlindSourcePlan.observeFirmware(28, fp955, "05190955", null))
    }

    @Test
    fun `observed shared 839 build is AIS candidate even without comparable incremental but not identity`() {
        val arm = listOf("arm64-v8a")
        for (incremental in listOf(null, "", "non-numeric", "05190839")) {
            val candidate = BlindSourcePlan.observeFirmware(28, fp839, incremental, arm)
            assertEquals(BlindSourcePlan.FirmwareObservation.AIS_CANDIDATE, candidate)
            assertTrue(candidate.label.contains("车型待核实"))
        }
        assertEquals(BlindSourcePlan.FirmwareObservation.UNKNOWN, BlindSourcePlan.observeFirmware(28, fp839, "05190955", arm))
        assertEquals(BlindSourcePlan.FirmwareObservation.UNKNOWN, BlindSourcePlan.observeFirmware(28, fpOther, "non-numeric", arm))
        assertEquals(BlindSourcePlan.FirmwareObservation.UNKNOWN, BlindSourcePlan.observeFirmware(30, fp839, null, arm))
        assertEquals(BlindSourcePlan.FirmwareObservation.UNKNOWN, BlindSourcePlan.observeFirmware(28, fp839, null, listOf("x86_64")))
        assertFalse(BlindSourcePlan.resolve(c11(fp839).copy(confirmedC11 = false)).matched)
        val plan = BlindSourcePlan.resolve(c11(fp839))
        assertEquals(BlindSourcePlan.SourceKind.PHYSICAL_SIDES, plan.kind)
        assertEquals(BlindSourcePlan.Backend.C11_AIS_PHYSICAL, plan.backend)
        assertEquals(plan, BlindSourcePlan.resolve(c11(fp839), BlindSourcePlan.SourceKind.PHYSICAL_SIDES))
        assertFalse(plan.needsVpnReview)
        assertTrue(plan.needsAuthorizedOemSource)
        assertFalse(plan.ready)
        assertFalse(BlindSourcePlan.resolve(c11(fp839), BlindSourcePlan.SourceKind.C11_FOUR_IN_ONE).matched)
    }

    @Test
    fun `839 raw frames cannot enter any encoded route even with valid evidence`() {
        val plan = BlindSourcePlan.resolve(c11(fp839))
        val evidence = BlindEncodedInput.Evidence(true, true, true, true)
        for (route in BlindEncodedInput.Route.values()) {
            assertNull(BlindEncodedInput().begin(plan, route, evidence, 100L, 50L))
        }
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
