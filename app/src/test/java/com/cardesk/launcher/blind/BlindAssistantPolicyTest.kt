package com.cardesk.launcher.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BlindAssistantPolicy] 纯 JVM 单测：锁定乐盯补盲助手的安装判定、代授权脚本与无障碍判定。
 */
class BlindAssistantPolicyTest {

    @Test
    fun `needsInstall covers missing older and same-or-newer versions`() {
        assertTrue("没装就要装", BlindAssistantPolicy.needsInstall(installed = false, installedVersionCode = 0L))
        assertTrue("旧版本要覆盖升级", BlindAssistantPolicy.needsInstall(installed = true, installedVersionCode = 529L))
        assertFalse("同版本不再重复装", BlindAssistantPolicy.needsInstall(installed = true, installedVersionCode = 530L))
        assertFalse("更新版本不回退", BlindAssistantPolicy.needsInstall(installed = true, installedVersionCode = 531L))
    }

    @Test
    fun `grant script covers all special permissions 乐盯 needs`() {
        val script = BlindAssistantPolicy.buildGrantScript()
        // pm grant 类
        assertTrue(script.contains("pm grant com.leaplay.blindassistant android.permission.WRITE_SECURE_SETTINGS"))
        assertTrue(script.contains("pm grant com.leaplay.blindassistant android.car.permission.CAR_POWERTRAIN"))
        assertTrue(script.contains("pm grant com.leaplay.blindassistant com.leapmotor.hmiutils.HMI_UTILS_SERVICE"))
        // AppOps 类
        assertTrue(script.contains("appops set com.leaplay.blindassistant SYSTEM_ALERT_WINDOW allow"))
        assertTrue(script.contains("appops set com.leaplay.blindassistant WRITE_SETTINGS allow"))
        assertTrue(script.contains("appops set com.leaplay.blindassistant ACTIVATE_VPN allow"))
        // 无障碍
        assertTrue(script.contains(BlindAssistantPolicy.A11Y_COMPONENT))
        assertTrue(script.contains("settings put secure accessibility_enabled 1"))
        // 哨兵
        assertTrue(script.endsWith("echo " + BlindAssistantPolicy.SCRIPT_DONE_MARK))
    }

    @Test
    fun `grant script merges accessibility list without overwriting existing services`() {
        val script = BlindAssistantPolicy.buildGrantScript()
        // 先读当前值，已包含则不动，否则追加（绝不整体覆盖原车已有服务）
        assertTrue(script.contains("settings get secure enabled_accessibility_services"))
        assertTrue(script.contains("grep -q"))
        assertTrue(script.contains("enabled_accessibility_services \"\$cur:"))
    }

    @Test
    fun `grant script rejects illegal package name`() {
        var threw = false
        try {
            BlindAssistantPolicy.buildGrantScript("com.bad; reboot")
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("非法包名必须被拒绝，防止拼进 shell 注入", threw)
    }

    @Test
    fun `script done marker only matches complete output`() {
        assertTrue(BlindAssistantPolicy.isScriptDone("some output\n" + BlindAssistantPolicy.SCRIPT_DONE_MARK + "\n"))
        assertFalse(BlindAssistantPolicy.isScriptDone("some output without marker"))
        assertFalse(BlindAssistantPolicy.isScriptDone(""))
    }

    @Test
    fun `a11y enabled check matches component in colon list`() {
        assertTrue(
            BlindAssistantPolicy.isA11yEnabled(
                "com.other/.Svc:" + BlindAssistantPolicy.A11Y_COMPONENT,
            ),
        )
        assertTrue(BlindAssistantPolicy.isA11yEnabled(BlindAssistantPolicy.A11Y_COMPONENT))
        assertFalse(BlindAssistantPolicy.isA11yEnabled("com.other/.Svc"))
        assertFalse(BlindAssistantPolicy.isA11yEnabled(null))
        assertFalse(BlindAssistantPolicy.isA11yEnabled("null"))
    }

    @Test
    fun `fused mode grants self package and self a11y component`() {
        val self = "com.cardesk.launcher"
        // 独立安装版：授权目标仍是乐盯包名
        assertEquals(BlindAssistantPolicy.PACKAGE, BlindAssistantPolicy.grantTarget(self, fused = false))
        // dex 融合版：授权目标改成桌面自身包名
        assertEquals(self, BlindAssistantPolicy.grantTarget(self, fused = true))

        val selfA11y = BlindAssistantPolicy.a11yComponent(self)
        assertEquals("$self/com.leapstare.adbui.WifiAdbAccessibilityService", selfA11y)
        assertEquals(
            "com.leaplay.blindassistant/com.leapstare.adbui.WifiAdbAccessibilityService",
            BlindAssistantPolicy.a11yComponent(),
        )
        // 融合版脚本里的包名与无障碍组件必须同时指向桌面自身
        val fusedScript = BlindAssistantPolicy.buildGrantScript(self, selfA11y)
        assertTrue(fusedScript.contains("pm grant $self android.permission.WRITE_SECURE_SETTINGS"))
        assertTrue(fusedScript.contains("appops set $self SYSTEM_ALERT_WINDOW allow"))
        assertTrue(fusedScript.contains(selfA11y))
        assertFalse(fusedScript.contains("pm grant com.leaplay.blindassistant "))
        assertTrue(BlindAssistantPolicy.isA11yEnabled("other/.Svc:$selfA11y", selfA11y))
    }
}
