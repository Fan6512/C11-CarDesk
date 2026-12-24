package com.cardesk.launcher.core.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.cardesk.launcher.MainActivity
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 悬浮球 / 侧边手势共用的「动作执行」。
 *
 * ## 为什么不各自 `performGlobalAction`
 *
 * 三条全局动作（返回 / 主页 / 最近）都要**失败兜底**：无障碍服务在某些车机上
 * 会被系统「优化」掉一半权限（`canPerformGestures=false`、或 global action 返回 false），
 * 这时如果静默失败，用户看到的就是「球点了没反应」。
 * 统一在这里判返回值 + 弹一句提示，排障时一眼知道是权限问题还是没点到。
 *
 * ## 为什么要回桌面也走 Intent
 *
 * 桌面是 `singleTask`，`FLAG_ACTIVITY_NEW_TASK` + `EXTRA_ACTION` 会走
 * `onNewIntent → handleGlobalDockIntent`，和全局 Dock 键走同一条路
 * （见 [MainActivity.EXTRA_ACTION]）。这样「悬浮球左滑开设置」和
 * 「Dock 设置键」效果完全一致，不用再维护第二套入口。
 */
internal object OverlayActions {

    /** 返回上一层。 */
    fun back(svc: AccessibilityService) {
        if (!global(svc, AccessibilityService.GLOBAL_ACTION_BACK)) {
            toast(svc, "返回失败：无障碍权限被系统限制")
        }
    }

    /** 回桌面（真正的 HOME）。 */
    fun home(svc: AccessibilityService) {
        if (!global(svc, AccessibilityService.GLOBAL_ACTION_HOME)) {
            toast(svc, "回主页失败：无障碍权限被系统限制")
        }
    }

    /** 最近任务。 */
    fun recents(svc: AccessibilityService) {
        if (!global(svc, AccessibilityService.GLOBAL_ACTION_RECENTS)) {
            toast(svc, "打不开最近任务：无障碍权限被系统限制")
        }
    }

    /**
     * 打开**我们的**最近任务页（桌面内置的那一页，不是系统 recents）。
     *
     * 多鱼那边上滑是系统 recents；我们桌面的 recents 页带「分屏 / 画中画」入口，
     * 对车机更实用，所以悬浮球上滑走这一条。
     */
    fun launcherRecents(svc: AccessibilityService) = toLauncher(svc, MainActivity.ACTION_RECENTS)

    /** 桌面设置。 */
    fun openSettings(svc: AccessibilityService) = toLauncher(svc, MainActivity.ACTION_SETTINGS)

    /** 应用抽屉。 */
    fun drawer(svc: AccessibilityService) = toLauncher(svc, MainActivity.ACTION_DRAWER)

    /**
     * 分屏：把「最近一次从桌面启动的应用」和桌面并排。
     *
     * 没有记录就提示一句 —— 悬空分屏（只有一个应用）在车机上会直接退回全屏，
     * 用户会以为坏了。
     */
    fun split(svc: AccessibilityService) {
        val pkg = Prefs(svc).lastAppPkg
        if (pkg.isBlank()) {
            toast(svc, "先打开一个应用，再双击悬浮球分屏")
            return
        }
        if (!SystemOps.startInSplit(svc, pkg)) {
            toast(svc, "这个应用不支持分屏")
            return
        }
        Logx.event(LogTags.SYS, "悬浮球：分屏", "pkg" to pkg)
    }

    /** 把动作带回桌面（进程内直调优先，和全局 Dock 一致）。 */
    private fun toLauncher(svc: AccessibilityService, action: String) {
        if (MainActivity.dispatchDockAction(action)) return
        val intent = Intent(svc, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MainActivity.EXTRA_ACTION, action)
        }
        runCatching { svc.startActivity(intent) }
            .onFailure { Logx.w(LogTags.SYS, "悬浮球：拉起桌面失败", it, "action" to action) }
    }

    private fun global(svc: AccessibilityService, action: Int): Boolean =
        runCatching { svc.performGlobalAction(action) }.getOrDefault(false)

    /** 当前前台应用包名（排障 / 分屏兜底用）。 */
    fun topPackage(svc: AccessibilityService): String? =
        runCatching { svc.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    private fun toast(svc: AccessibilityService, msg: String) {
        runCatching { Toast.makeText(svc, msg, Toast.LENGTH_SHORT).show() }
    }

    /** 让无障碍节点能用（保留引用，避免部分 ROM 把 root 判成 null）。 */
    internal fun touch(node: AccessibilityNodeInfo?) = Unit
}
