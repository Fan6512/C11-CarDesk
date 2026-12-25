package com.cardesk.launcher.blind

/**
 * 乐盯补盲助手的**安装与代授权策略**（纯 Kotlin，无 Android 依赖，可 JVM 单测）。
 *
 * ## 为什么是「代授权」而不是「复用桌面授权」
 *
 * Android 的权限是按**包名 / UID** 隔离的：桌面的 `WRITE_SECURE_SETTINGS`、悬浮窗等
 * 授权只对桌面自己生效，乐盯（`com.leaplay.blindassistant`）既不能继承也不能共用。
 * 但桌面握着**静默 shell 通道**（已连 ADB 或车友权限底座 `/api/exec`，见 `LeapShell`），
 * 可以用 `pm grant` / `appops set` / `settings put secure` 替乐盯把需要的权限一次授齐，
 * 效果等同于用户在系统里逐项手动打开。
 *
 * ## 乐盯需要的特殊授权（来自其 Manifest 实证）
 *
 * | 权限 | 授予方式 |
 * | --- | --- |
 * | `SYSTEM_ALERT_WINDOW`（悬浮窗） | `appops set ... SYSTEM_ALERT_WINDOW allow` |
 * | `WRITE_SECURE_SETTINGS`（写安全设置） | `pm grant ... android.permission.WRITE_SECURE_SETTINGS` |
 * | `WRITE_SETTINGS`（修改系统设置） | `appops set ... WRITE_SETTINGS allow` |
 * | `CAR_POWERTRAIN`（车控信号） | `pm grant ... android.car.permission.CAR_POWERTRAIN`（privileged，可能被拒，失败无害） |
 * | `com.leapmotor.hmiutils.HMI_UTILS_SERVICE`（HMI 桥） | `pm grant ...`（同上） |
 * | VPN 授权（`OemHdCaptureService` 是 `VpnService`） | `appops set ... ACTIVATE_VPN allow`（免去点「允许 VPN 连接」） |
 * | 无障碍（`com.leapstare.adbui.WifiAdbAccessibilityService`，自动点 USB 调试框） | 合并写 `settings put secure enabled_accessibility_services` |
 *
 * 普通权限（`INTERNET` / `FOREGROUND_SERVICE` / `RECEIVE_BOOT_COMPLETED`）安装即授予，无需处理。
 */
object BlindAssistantPolicy {

    /** 乐盯补盲助手包名。 */
    const val PACKAGE = "com.leaplay.blindassistant"

    /** 乐盯唯一入口 Activity。 */
    const val MAIN_ACTIVITY = "com.leaplay.blindassistant.MainActivity"

    /** 乐盯的无障碍服务组件（扁平化字符串，`enabled_accessibility_services` 用的格式）。 */
    const val A11Y_COMPONENT =
        "com.leaplay.blindassistant/com.leapstare.adbui.WifiAdbAccessibilityService"

    /** 乐盯无障碍服务的类名（dex 融合后组件归属桌面自身包名，类名不变）。 */
    const val A11Y_SERVICE_CLASS = "com.leapstare.adbui.WifiAdbAccessibilityService"

    /** 按包名拼出无障碍组件串（独立安装版传 [PACKAGE]，dex 融合版传桌面自身包名）。 */
    fun a11yComponent(pkg: String = PACKAGE): String = "$pkg/$A11Y_SERVICE_CLASS"

    /**
     * 授权目标包名：dex 融合版（乐盯代码已在本 APK 内）授权给桌面自身，
     * 独立安装版才授权给乐盯包名。
     */
    fun grantTarget(selfPackage: String, fused: Boolean): String =
        if (fused) selfPackage else PACKAGE

    /** 随桌面内置的 APK 版本（`app/src/main/assets/blind/leding.apk`，0.84-MOD92）。 */
    const val BUNDLED_VERSION_CODE = 530L
    const val BUNDLED_VERSION_NAME = "0.84-MOD92"

    /** 授权脚本跑完的哨兵标记（只代表脚本执行完毕，`pm grant` 失败不会中断后续项）。 */
    const val SCRIPT_DONE_MARK = "__BLIND_GRANT_OK__"

    private val PKG_RE = Regex("[A-Za-z0-9._]+")
    private val COMPONENT_RE = Regex("[A-Za-z0-9._]+/[A-Za-z0-9._$]+")

    /**
     * 是否需要安装/更新内置版本：
     * - 没装 → 需要；
     * - 已装但 `versionCode` 小于内置版本 → 需要（覆盖升级）；
     * - 已装同版本或更高 → 不需要（不打扰用户）。
     */
    fun needsInstall(installed: Boolean, installedVersionCode: Long): Boolean =
        !installed || installedVersionCode < BUNDLED_VERSION_CODE

    /**
     * 生成「代授权」shell 脚本：分号连接，任一项失败不中断后续；末尾输出 [SCRIPT_DONE_MARK]。
     *
     * 无障碍服务只做**合并**（读当前值 → 已包含则跳过 → 否则追加），
     * 绝不整体覆盖掉原车已有的无障碍服务。
     */
    fun buildGrantScript(pkg: String = PACKAGE, a11y: String = a11yComponent(pkg)): String {
        require(PKG_RE.matches(pkg)) { "非法包名: $pkg" }
        val sb = StringBuilder()
        fun cmd(c: String) {
            sb.append(c).append("; ")
        }
        // 1) development 级权限：pm grant 可授
        cmd("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
        // 2) privileged / signature 权限：普通包大概率被拒，但脚本分号继续，失败无害
        cmd("pm grant $pkg android.car.permission.CAR_POWERTRAIN")
        cmd("pm grant $pkg com.leapmotor.hmiutils.HMI_UTILS_SERVICE")
        // 3) 特殊 AppOps（pm grant 授不了）：悬浮窗 / 修改系统设置 / VPN 免弹窗
        cmd("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        cmd("appops set $pkg android:system_alert_window allow")
        cmd("appops set $pkg WRITE_SETTINGS allow")
        cmd("appops set $pkg android:write_settings allow")
        cmd("appops set $pkg ACTIVATE_VPN allow")
        cmd("appops set $pkg android:activate_vpn allow")
        // 4) 无障碍服务：安全合并，不覆盖原车已有服务
        if (COMPONENT_RE.matches(a11y)) {
            // 类名允许 $（内部类分隔符）；命令嵌在双引号 shell 串里，$ 必须转义成 \$ 防变量展开
            val flatSh = a11y.replace("$", "\\$")
            cmd("cur=\$(settings get secure enabled_accessibility_services)")
            cmd(
                "if [ -z \"\$cur\" ] || [ \"\$cur\" = \"null\" ]; then " +
                    "settings put secure enabled_accessibility_services \"$flatSh\"; " +
                    "elif echo \"\$cur\" | grep -q \"$flatSh\"; then :; " +
                    "else settings put secure enabled_accessibility_services \"\$cur:$flatSh\"; fi",
            )
            cmd("settings put secure accessibility_enabled 1")
        }
        sb.append("echo ").append(SCRIPT_DONE_MARK)
        return sb.toString()
    }

    /** 脚本是否完整跑完（输出里带哨兵标记）。 */
    fun isScriptDone(output: String): Boolean = output.contains(SCRIPT_DONE_MARK)

    /** 无障碍服务是否已在系统启用列表里（与 `enabled_accessibility_services` 冒号串比较）。 */
    fun isA11yEnabled(currentServices: String?, component: String = A11Y_COMPONENT): Boolean =
        currentServices.orEmpty()
            .split(':')
            .map { it.trim() }
            .any { it.equals(component, ignoreCase = true) }
}
