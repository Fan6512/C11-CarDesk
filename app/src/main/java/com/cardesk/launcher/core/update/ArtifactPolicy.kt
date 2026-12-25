package com.cardesk.launcher.core.update

/** C11EVDesk 的发布信任边界，与设置/远端清单完全独立。 */
object ArtifactPolicy {
    // 三方应用仓代码休眠；禁止由本地文件或远端清单改变。
    const val THIRD_PARTY_APK_ENABLED = false
    // 本项目独立可信发布源与签名策略尚未建立。保留自更新框架，但不访问/安装上游包。
    const val TRUSTED_SELF_UPDATE_ENABLED = false
    const val DISABLED_REASON = "独立版尚未启用可信 APK 发布源；应用内安装已停用"

    fun allowsInstall(ownPackage: Boolean): Boolean =
        if (ownPackage) TRUSTED_SELF_UPDATE_ENABLED else THIRD_PARTY_APK_ENABLED
}
