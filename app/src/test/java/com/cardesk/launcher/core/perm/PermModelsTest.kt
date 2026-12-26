package com.cardesk.launcher.core.perm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 权限目录、启动弹窗策略、shell 脚本生成与运行时权限串行批次的纯 JVM 单测。
 * 不依赖 Android 框架，可在任意 JRE 下直接跑。
 */
class PermModelsTest {
    @Test fun uncertainSecureSettingIsNotADenialOrGrant() {
        val states = listOf(PermItemStatus(PermId.SECURE_SETTINGS, false, unconfirmed = true))
        assertFalse(PermCatalog.shouldPromptStartupDialog(states))
        assertTrue(PermId.SECURE_SETTINGS in PermCatalog.missingIds(states))
        assertTrue(PermCatalog.shouldPromptStartupDialog(states + PermItemStatus(PermId.READ_LOGS, false)))
    }

    @Test fun batchGrantsExcludeUnknownAndOnlyDeveloperPermissionsUseAdb() {
        val states = snapshot(PermId.SECURE_SETTINGS, PermId.OVERLAY).map {
            if (it.id == PermId.SECURE_SETTINGS) it.copy(unconfirmed = true) else it
        }
        assertEquals(listOf(PermId.OVERLAY), PermCatalog.deniedIds(states))
        assertEquals(listOf(PermId.SECURE_SETTINGS), PermCatalog.unconfirmedIds(states))
        assertFalse(PermCatalog.allConfirmed(states))
        assertFalse(PermCatalog.allConfirmed(emptyList()))
        assertTrue(PermCatalog.allConfirmed(snapshot()))
        assertEquals(listOf(PermId.SECURE_SETTINGS, PermId.READ_LOGS),
            PermCatalog.adbGrantIds(PermCatalog.ALL.map { it.id }))
        assertTrue(PermCatalog.summary(states).contains("待确认 1"))
    }

    @Test fun manualReadbackDoesNotTreatShellCompletionAsPermissionOrDenial() {
        assertEquals(ManualGrantReadback.PENDING, ManualGrantReadback.fromChecks(true, false, true))
        assertEquals(ManualGrantReadback.PENDING, ManualGrantReadback.fromChecks(true, true, false))
        assertEquals(ManualGrantReadback.NOT_CONFIRMED, ManualGrantReadback.fromChecks(false, false, true))
        assertEquals(ManualGrantReadback.LOG_READ_UNVERIFIED, ManualGrantReadback.fromChecks(false, true, true))
        assertEquals(ManualGrantReadback.LOG_READ_UNVERIFIED, ManualGrantReadback.fromChecks(true, true, true))
        assertEquals(ManualGrantReadback.CONFIRMED, ManualGrantReadback.fromChecks(true, true, true, readable = true))
    }

    @Test fun permissionDeclarationAndAppOpsCannotClaimActualReadability() {
        val unchecked = PermCatalog.readLogsStatus(true, true, false, false, "未验证")
        assertFalse(unchecked.granted)
        assertTrue(unchecked.unconfirmed)
        assertFalse(PermId.READ_LOGS in PermCatalog.deniedIds(listOf(unchecked)))
        val blocked = PermCatalog.readLogsStatus(true, false, true, false, "明确拒绝")
        assertFalse(blocked.granted)
        assertFalse(blocked.unconfirmed)
        assertTrue(PermId.READ_LOGS in PermCatalog.deniedIds(listOf(blocked)))
        assertTrue(PermCatalog.readLogsStatus(true, true, false, true, "已验证").granted)
    }

    private fun snapshot(vararg denied: PermId): List<PermItemStatus> =
        PermCatalog.ALL.map { PermItemStatus(it.id, granted = it.id !in denied, detail = "") }

    @Test
    fun `权限目录包含 9 项且必需四项齐备`() {
        assertEquals(9, PermCatalog.ALL.size)
        assertEquals(9, PermCatalog.ALL.map { it.id }.toSet().size)
        val required = PermCatalog.ALL.filter { it.tier == PermTier.REQUIRED }.map { it.id }.toSet()
        assertEquals(
            setOf(PermId.SECURE_SETTINGS, PermId.READ_LOGS, PermId.STORAGE, PermId.OVERLAY),
            required,
        )
        assertEquals(PermTier.OPTIONAL, PermCatalog.spec(PermId.RECORD_AUDIO).tier)
    }

    @Test
    fun `启动弹窗策略_全齐不弹_仅可选缺失不弹_推荐或必需缺失弹`() {
        assertFalse(PermCatalog.shouldPromptStartupDialog(snapshot()))
        assertFalse(PermCatalog.shouldPromptStartupDialog(snapshot(PermId.RECORD_AUDIO)))
        assertTrue(PermCatalog.shouldPromptStartupDialog(snapshot(PermId.LOCATION)))
        assertTrue(PermCatalog.shouldPromptStartupDialog(snapshot(PermId.NOTIFICATION)))
        assertTrue(PermCatalog.shouldPromptStartupDialog(snapshot(PermId.OVERLAY)))
    }

    @Test
    fun `汇总文案与缺失标题顺序稳定`() {
        val snap = snapshot(PermId.OVERLAY, PermId.LOCATION)
        assertEquals("必需 3/4 · 推荐 3/4 · 可选 1/1", PermCatalog.summary(snap))
        assertEquals(listOf("悬浮窗权限", "定位权限"), PermCatalog.missingTitles(snap))
        assertEquals(listOf(PermId.OVERLAY), PermCatalog.missingIds(snap, PermTier.REQUIRED))
    }

    @Test
    fun `无障碍白名单合并_不丢已有_不重复_兼容 null`() {
        val mine = "com.cardesk.launcher/com.cardesk.launcher.core.a11y.LeapA11yService"
        assertEquals(mine, PermCatalog.mergeColonList(null, mine))
        assertEquals(mine, PermCatalog.mergeColonList("", mine))
        assertEquals(mine, PermCatalog.mergeColonList("null", mine))
        val merged = PermCatalog.mergeColonList("com.other/.A11y", mine)
        assertEquals("com.other/.A11y:$mine", merged)
        assertEquals("com.other/.A11y:$mine", PermCatalog.mergeColonList(merged, mine))
    }

    @Test
    fun `shell 脚本用 appops 授悬浮窗和写设置_不滥用 pm grant`() {
        val script = PermCatalog.buildShellScript(
            pkg = "com.cardesk.launcher",
            ids = listOf(PermId.OVERLAY, PermId.WRITE_SETTINGS),
            nlComponents = emptyList(),
            a11yFlat = "",
        )
        assertTrue(script.contains("appops set com.cardesk.launcher SYSTEM_ALERT_WINDOW allow"))
        assertTrue(script.contains("appops set com.cardesk.launcher WRITE_SETTINGS allow"))
        assertFalse(script.contains("pm grant"))
        assertTrue(script.trim().endsWith("echo ${PermCatalog.SCRIPT_DONE_MARK}"))
    }

    @Test
    fun `shell 脚本只生成所选权限的命令`() {
        val script = PermCatalog.buildShellScript(
            pkg = "com.cardesk.launcher",
            ids = setOf(PermId.SECURE_SETTINGS, PermId.LOCATION),
            nlComponents = listOf("com.cardesk.launcher/com.cardesk.launcher.core.media.MediaNotificationListener"),
            a11yFlat = "com.cardesk.launcher/com.cardesk.launcher.core.a11y.LeapA11yService",
        )
        assertTrue(script.contains("pm grant com.cardesk.launcher android.permission.WRITE_SECURE_SETTINGS"))
        assertTrue(script.contains("appops set com.cardesk.launcher android:fine_location allow"))
        assertFalse(script.contains("READ_LOGS"))
        assertFalse(script.contains("allow_listener"))
        assertFalse(script.contains("accessibility_services"))
    }

    @Test
    fun `通知与无障碍脚本正确生成且过滤非法组件防注入`() {
        val goodFlat = "com.cardesk.launcher/com.cardesk.launcher.core.media.MediaNotificationListener"
        val a11yFlat = "com.cardesk.launcher/com.cardesk.launcher.core.a11y.LeapA11yService"
        val script = PermCatalog.buildShellScript(
            pkg = "com.cardesk.launcher",
            ids = setOf(PermId.NOTIFICATION, PermId.ACCESSIBILITY),
            nlComponents = listOf(goodFlat, "evil; reboot", "a/b; rm -rf /"),
            a11yFlat = a11yFlat,
        )
        assertTrue(script.contains("cmd notification allow_listener $goodFlat"))
        assertFalse(script.contains("reboot"))
        assertFalse(script.contains("rm -rf"))
        // 无障碍必须先读旧值再合并，绝不允许直接覆盖成单条
        assertTrue(script.contains("cur=\$(settings get secure enabled_accessibility_services)"))
        assertTrue(script.contains("grep -q"))
        assertTrue(script.contains("settings put secure accessibility_enabled 1"))
    }

    @Test
    fun `无障碍组件类名含美元符时在 shell 双引号中正确转义`() {
        val flatWithDollar = "com.cardesk.launcher/com.cardesk.launcher.core.a11y.LeapA11yService\$Inner"
        val script = PermCatalog.buildShellScript(
            pkg = "com.cardesk.launcher",
            ids = setOf(PermId.ACCESSIBILITY),
            nlComponents = emptyList(),
            a11yFlat = flatWithDollar,
        )
        // 类名中的 $ 必须转义成 \$，否则 shell 会把它当变量展开导致写入的组件名损坏
        assertTrue(script.contains("LeapA11yService\\\$Inner"))
        assertFalse(script.contains("LeapA11yService\$Inner"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `非法包名直接拒绝`() {
        PermCatalog.buildShellScript("bad; pkg", setOf(PermId.OVERLAY), emptyList(), "")
    }

    @Test
    fun `运行时权限批次严格串行且定位优先_特殊权限不混入`() {
        val batches = PermCatalog.runtimeBatches(
            listOf(PermId.RECORD_AUDIO, PermId.STORAGE, PermId.LOCATION, PermId.OVERLAY, PermId.STORAGE),
        )
        assertEquals(3, batches.size)
        assertEquals(PermCatalog.REQ_CENTER_LOCATION, batches[0].requestCode)
        assertEquals(PermCatalog.REQ_CENTER_STORAGE, batches[1].requestCode)
        assertEquals(PermCatalog.REQ_CENTER_AUDIO, batches[2].requestCode)
        val codes = batches.map { it.requestCode }
        // 避开上游 4401/4402/4403 和 0x5105，防止误触 MainActivity 旧分支
        assertFalse(codes.any { it in 4401..4403 || it == 0x5105 })
        assertNotEquals(codes[0], codes[1])
        assertEquals(2, batches[0].permissions.size)
        assertTrue(PermCatalog.runtimeBatches(listOf(PermId.NOTIFICATION, PermId.ACCESSIBILITY)).isEmpty())
    }
}
