package com.cardesk.launcher.core.a11y

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 无障碍服务（P4）。
 *
 * 它只做两件事，都不碰用户数据：
 *
 * 1. **界面点歌**：把歌名填进目标音乐 App 的搜索框，再点第一条结果
 *    （只在用户在设置页点「点歌测试」或说了「播放 X」之后才动，且 30 秒后自动放弃）；
 * 2. **拦截**：说完话后的 N 秒窗口内，原车音乐 / 地图被拉起来就按两次返回。
 *
 * 没有「读屏幕内容上传」「持续监听输入」这类行为 —— 车机是本地 App，
 * 用户对无障碍的容忍度很低，多做一件事都是负担。
 */
class LeapA11yService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching { serviceInfo = LeapA11y.configOf() }
        LeapA11y.attach(this)
        // 悬浮球 / 侧边手势都挂在无障碍服务上（TYPE_ACCESSIBILITY_OVERLAY 只能由
        // 无障碍服务 addView）。这里按设置把该挂的挂上，服务重建时也会自动恢复。
        runCatching { com.cardesk.launcher.core.overlay.OverlayGestures.apply(this) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString()
        val cls = e.className?.toString()
        // 第328轮：仪表遮罩要按「指定应用在前台」决定是否显示。无障碍是全系统事件，
        // 这里记下最近一次窗口切换的包名，遮罩服务只读这个 volatile 值即可，
        // 不必再自己起一条轮询（车机后台越轻越好）。
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!pkg.isNullOrBlank()) LeapA11y.lastTopPkg = pkg
            com.cardesk.launcher.vehicle.Camera360Link.onWindowChanged(pkg)
        }
        runCatching { LeapA11y.onEvent(this, pkg, cls) }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        // 窗口必须跟着服务一起撤：无障碍被关掉后继续留着的浮窗点不动，比没有更糟。
        runCatching { com.cardesk.launcher.core.overlay.OverlayGestures.detachAll() }
        LeapA11y.detach(this)
        com.cardesk.launcher.vehicle.Camera360Link.onWindowChanged(null)
        super.onDestroy()
    }
}
