package com.cardesk.launcher.core.diagnostics

import org.junit.Assert.*
import org.junit.Test

class LocalCapabilitySnapshotTest {
    private val fixture = LocalCapabilitySnapshot.Raw("Public Model","msmnile_gvmq","qti_product","9",28,
        "05190955",listOf("arm64-v8a","armeabi-v7a"),false,true,false,true,false,2)

    @Test
    fun `only public safe device fields and unknown permission projection are shareable`() {
        val s = LocalCapabilitySnapshot.sanitize(fixture)
        assertEquals("Public Model",s.model); assertEquals("05190955",s.build)
        assertEquals(listOf("arm64-v8a","armeabi-v7a"),s.abis)
        assertNull(s.secureSettings) // false secure read may be a firmware false negative
        assertEquals(true,s.overlay); assertEquals(false,s.accessibility)
        assertTrue(s.summary().contains("目标车型 C11 · 本机待核实"))
        assertTrue(s.summary().contains("原厂环影共享接口: 待核实"))
        assertTrue(s.summary().contains("侧视推流共享接口: 待核实"))
        assertTrue(s.summary().contains("仅存在性，不代表共享授权"))
        assertTrue(s.summary().contains("写安全设置: 待核实"))
        assertTrue(s.summary().contains("无障碍: 未开启"))
    }

    @Test
    fun `diagnostics export only firmware candidate label with source authorization unknown`() {
        val observation = com.cardesk.launcher.blind.BlindSourcePlan.FirmwareObservation.RING_CANDIDATE
        val s = LocalCapabilitySnapshot.sanitize(fixture.copy(blindFirmware = observation))
        assertEquals(observation, s.blindFirmware)
        assertTrue(s.summary().contains("补盲自动匹配: 环影读取候选（车型待核实）"))
        assertTrue(s.summary().contains("原厂环影共享接口: 待核实"))
        assertTrue(s.summary().contains("侧视推流共享接口: 待核实"))
        assertFalse(s.summary().contains("qti/msmnile_gvmq/"))
    }

    @Test
    fun `malformed or suspicious build text never survives snapshot or clipboard summary`() {
        val invalid = fixture.copy(model="1HGBH41JXMN109186",device="192.168.0.1",product="TOKEN fake-secret",
            release="9\nsecret",sdk=0,build="qti/device:build/private",abis=listOf("arm64-v8a","untrusted-abi"),
            systemUid=null,platformSignature=null,overlay=null,accessibility=null,cameras=100)
        val s = LocalCapabilitySnapshot.sanitize(invalid)
        assertNull(s.model); assertNull(s.device); assertNull(s.product); assertNull(s.release); assertNull(s.sdk)
        assertNull(s.build); assertNull(s.abis); assertNull(s.cameras)
        for (value in listOf(invalid.model,invalid.device,invalid.product,invalid.release,invalid.build,"untrusted-abi"))
            assertFalse(s.summary().contains(requireNotNull(value)))
        assertNull(LocalCapabilitySnapshot.sanitize(fixture.copy(model="123456789",build="A".repeat(49))).model)
        assertNull(LocalCapabilitySnapshot.sanitize(fixture.copy(build="A".repeat(49))).build)
        assertNull(LocalCapabilitySnapshot.sanitize(fixture.copy(build="username@example.com")).build)
        assertNull(LocalCapabilitySnapshot.sanitize(fixture.copy(model="AA-BB-CC-DD-EE-FF",device="+123-456-7890")).model)
        assertNull(LocalCapabilitySnapshot.sanitize(fixture.copy(device="+123-456-7890")).device)
        assertEquals(0,LocalCapabilitySnapshot.sanitize(fixture.copy(cameras=0)).cameras)
        assertTrue(s.summary().contains("桌面应用身份（系统UID）: 待核实"))
    }

    @Test
    fun `release version rejects IPv4 shaped text without discarding public device fields`() {
        val ipLike = LocalCapabilitySnapshot.sanitize(fixture.copy(release="192.168.0.1"))
        assertNull(ipLike.release)
        assertFalse(ipLike.summary().contains("192.168.0.1"))
        assertEquals("Public Model",ipLike.model)
        assertEquals(fixture.abis,ipLike.abis)
        for (version in listOf("9","9.0","9.0.1"))
            assertEquals(version,LocalCapabilitySnapshot.sanitize(fixture.copy(release=version)).release)
    }

    @Test
    fun `single owner starts empty and late reads cannot republish after invalidation or page switch`() {
        val owner = LocalCapabilityOwner()
        val p = owner.enter(); val s = LocalCapabilitySnapshot.sanitize(fixture)
        assertNull(owner.current()); assertNull(owner.current(p))
        val r1 = owner.begin(p)!!; assertTrue(owner.active(p,r1)); owner.invalidate(p)
        assertFalse(owner.active(p,r1)); assertFalse(owner.publish(p,r1,s)); assertNull(owner.current())
        val r2 = owner.begin(p)!!; val r3 = owner.begin(p)!!
        assertFalse(owner.publish(p,r2,s)); assertTrue(owner.publish(p,r3,s)); assertSame(s,owner.current(p))
        val next = owner.enter(); assertNull(owner.current()); owner.leave(p)
        val r4 = owner.begin(next)!!; assertTrue(owner.publish(next,r4,s)); assertSame(s,owner.current(next))
        owner.leave(next); assertNull(owner.current()); assertFalse(owner.publish(next,r4,s)); assertNull(owner.begin(next))
    }

    @Test
    fun `diagnostic entry stays on public read-only APIs and manual local clipboard`() {
        // Static boundary supplement; Robolectric route test separately verifies unread entry.
        fun source(path: String) = sequenceOf(java.io.File("src/main/java/$path"),java.io.File("app/src/main/java/$path"))
            .first { it.isFile }.readText()
        val collector = source("com/cardesk/launcher/core/diagnostics/LocalCapabilities.kt")
        val page = source("com/cardesk/launcher/ui/LocalCapabilityPage.kt")
        val reader = source("com/cardesk/launcher/core/diagnostics/BlindFirmwareReader.kt")
        assertTrue(reader.contains("BlindSourcePlan.observeFirmware(Build.VERSION.SDK_INT, Build.FINGERPRINT,"))
        assertTrue(collector.contains("cameraIdList?.size")); assertTrue(page.contains("setPrimaryClip"))
        for (forbidden in listOf("Build.FINGERPRINT","Build.getSerial","Settings.Secure.ANDROID_ID","getDeviceId(",
            "openCamera(","requestPermissions(","tryPrivilegedSelfGrant(","grantViaShellBlocking(","ProcessBuilder(",
            "startActivity(","SystemProperties.get(","HttpURLConnection","URL(","BluetoothAdapter.getAddress(")) {
            assertFalse("Unexpected diagnostic boundary: $forbidden",collector.contains(forbidden) || page.contains(forbidden) ||
                (forbidden != "Build.FINGERPRINT" && reader.contains(forbidden)))
        }
    }

}
