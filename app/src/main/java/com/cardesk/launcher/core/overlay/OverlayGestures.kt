package com.cardesk.launcher.core.overlay

import android.accessibilityservice.AccessibilityService
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.a11y.LeapA11yService
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 侧边手势的总开关与生命周期。
 *
 * ## 谁负责挂载
 *
 * 只有 [LeapA11yService] 在 `onServiceConnected` 里调 [apply] —— 这依赖无障碍服务
 * 上下文（`TYPE_ACCESSIBILITY_OVERLAY` 必须由无障碍服务 addView）。
 * 设置页只改 [Prefs]，然后调 [refresh] 让服务重建，**不自己 addView**。
 */
object OverlayGestures {

    private var edge: EdgeGestureOverlay? = null

    /** 无障碍服务连上 / 断开时调用；也用于设置变更后的重建。 */
    fun apply(svc: AccessibilityService) {
        val prefs = Prefs(svc)
        // 侧边手势
        if (prefs.edgeGestureOn) {
            if (edge == null) {
                edge = EdgeGestureOverlay(svc).also { it.show() }
            }
        } else {
            edge?.detach()
            edge = null
        }
        Logx.event(
            LogTags.SYS,
            "浮层手势已同步",
            "edge" to prefs.edgeGestureOn,
        )
    }

    /** 无障碍断开：窗口必须跟着撤，否则会留下点不动的空壳。 */
    fun detachAll() {
        edge?.detach()
        edge = null
    }

    /** 设置页改完开关后调这个（服务没连上就什么都不做，等连上时 apply 会自动挂）。 */
    fun refresh(svc: AccessibilityService?) {
        val s = svc ?: return
        runCatching { apply(s) }
            .onFailure { Logx.w(LogTags.SYS, "浮层手势重建失败", it) }
    }

    /** 当前是否挂着边手势。 */
    fun edgeAttached(): Boolean = edge != null
}
