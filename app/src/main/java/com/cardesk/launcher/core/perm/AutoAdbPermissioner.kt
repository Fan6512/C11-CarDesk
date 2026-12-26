package com.cardesk.launcher.core.perm

import android.content.Context
import com.cardesk.launcher.vehicle.leap.LeapLink

/**
 * The ordinary permissions panel uses only an explicitly established local ADB connection.
 * It never opens a debugging endpoint or delegates grants to a generic command service.
 * Normal Android runtime permission prompts/settings remain the fallback.
 */
object AutoAdbPermissioner {
    private val flowLock = Any()

    fun provisionBlocking(
        context: Context,
        ids: Collection<PermId>,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
    ): PermissionCenter.ShellGrantOutcome = synchronized(flowLock) {
        val app = context.applicationContext
        val statuses = PermissionCenter.checkAll(app, freshProbe = true)
        if (!manual || !shouldContinue()) {
            return@synchronized PermissionCenter.ShellGrantOutcome(statuses, false, "需要用户主动发起授权")
        }
        val pending = statuses.filter { it.id in ids && !it.granted }.map { it.id }
        if (pending.isEmpty()) {
            return@synchronized PermissionCenter.ShellGrantOutcome(statuses, false, "所选权限均已具备")
        }
        val adbTargets = PermCatalog.adbGrantIds(pending)
        if (adbTargets.isEmpty()) {
            return@synchronized PermissionCenter.ShellGrantOutcome(statuses, false, "请在系统权限窗口或设置页确认所选权限")
        }
        val connection = LeapLink.authorizedConnection() ?: return@synchronized PermissionCenter.ShellGrantOutcome(
            statuses, false, "ADB 尚未连接，请在设置 → ADB 调试中主动连接并完成系统确认；其他权限可在系统设置办理",
        )
        val executor = PermissionCenter.ShellExecutor { script, timeout ->
            if (!shouldContinue()) "" else connection.shell(script, timeout).orEmpty()
        }
        PermissionCenter.grantViaShellBlocking(
            app, adbTargets, executor, onProgress, channelName = "已连接 ADB",
        )
    }
}
