package com.cardesk.launcher.core.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import kotlin.math.abs

/**
 * 侧边（边缘）手势条：车友「多鱼桌面」那套边缘手势，落到我们的无障碍服务上。
 *
 * ## 手势表（第三百五十八轮改过竖滑）
 *
 * | 操作 | 动作 |
 * |---|---|
 * | **向下**划一小段 | 返回 |
 * | **向下**划一大段 | 回桌面 |
 * | 向右划一小段 | 返回 |
 * | 向右划一大段 | 回桌面 |
 * | 上滑 | 最近任务 |
 * | 长按 | 分屏 |
 *
 * 竖滑与桌面内那条（[com.cardesk.launcher.ui.LauncherView] 的左缘手势）
 * **同一套语义**：短 = 退一步，长 = 去大目标。老版这里是「下滑 = 回桌面」，
 * 与桌面内「短滑 = 返回」对不上 —— 同一台车两处手感不同，最容易被当成 bug。
 *
 * 右缘反向：向左划入 = 返回（单屏车机上右手操作更顺手）。
 *
 * ## 为什么是「两条窄窗」而不是「监听整个屏幕边缘」
 *
 * 无障碍服务拿不到全局触摸流（除非 INJECT_EVENTS + 顶层窗口监听，代价太大）。
 * 车机场景最省事的做法就是在左右各挂一条 18dp 宽的透明窗，只吃这 18dp 里的触摸：
 * 命中就拦截，命不中本来也不在窗口里。宽度再放大就会开始吃掉列表边缘的滑动。
 *
 * ## 顶部/底部为什么要让开
 *
 * 车机下拉状态栏、底部原车 Dock 都在屏幕最边上；条子如果贴到顶/底，
 * 用户想拉状态栏会先被我们吃掉一次点击。所以上下各让 44dp / 28dp。
 */
class EdgeGestureOverlay(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = Prefs(svc)
    private val main = Handler(Looper.getMainLooper())
    private val density = svc.resources.displayMetrics.density

    private val bars = mutableListOf<View>()

    private val screenW: Int get() = svc.resources.displayMetrics.widthPixels
    private val screenH: Int get() = svc.resources.displayMetrics.heightPixels

    fun show() {
        if (bars.isNotEmpty()) return
        // 只挂左侧：用户要求右侧边缘不生效（不拦原车右侧手势）。
        addBar(left = true)
        Logx.event(LogTags.SYS, "侧边手势已挂载（仅左侧）")
    }

    fun detach() {
        for (v in bars.toList()) runCatching { wm.removeView(v) }
        bars.clear()
    }

    private fun addBar(left: Boolean) {
        val width = dp(18f)
        val topGap = dp(44f)
        val bottomGap = dp(28f)
        val view = View(svc)
        val params = WindowManager.LayoutParams(
            width,
            (screenH - topGap - bottomGap).coerceAtLeast(dp(200f)),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or (if (left) Gravity.START else Gravity.END)
            x = 0
            y = topGap
        }
        view.setOnTouchListener(BarTouch(left))
        runCatching { wm.addView(view, params) }
            .onFailure {
                Logx.w(LogTags.SYS, "侧边手势挂载失败", it, "left" to left)
                return
            }
        bars.add(view)
    }

    /** 一条边缘条的触摸判定。 */
    private inner class BarTouch(private val left: Boolean) : View.OnTouchListener {

        private var downX = 0f
        private var downY = 0f
        private var fired = false

        private val longPress = Runnable {
            if (fired) return@Runnable
            fired = true
            OverlayActions.split(svc)
        }

        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    fired = false
                    main.postDelayed(longPress, 600L)
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > dp(14f) || abs(dy) > dp(14f)) main.removeCallbacks(longPress)
                }

                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (!fired) {
                        fired = true
                        judge(ev.rawX - downX, ev.rawY - downY)
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    fired = true
                }
            }
            return true
        }

        private fun judge(dx: Float, dy: Float) {
            val adx = abs(dx)
            val ady = abs(dy)
            // 用户反馈：短滑阈值太小（46dp），边缘一碰就触发返回；
            // 长滑阈值也偏小（150dp），要划到约四分之一屏才算「长滑回主页」。
            // 阈值改用物理像素按屏宽比例算，不同分辨率手感一致。
            val far = (screenW * 0.25f).coerceAtLeast(dp(220f).toFloat())    // 长滑 ≈ 四分之一屏
            val near = (screenW * 0.12f).coerceAtLeast(dp(90f).toFloat())     // 短滑，明显加长避免误触
            val vertical = dp(140f).toFloat()
            val right = if (left) dx > 0 else dx < 0
            when {
                // 竖滑：短 = 返回，长 = 回主页（与桌面内旧手感同语义）。
                ady > adx && dy > 0 && ady >= far -> OverlayActions.home(svc)
                ady > adx && dy > 0 && ady >= near -> OverlayActions.back(svc)
                // 上滑仍是最近任务：往上「推走当前任务」是车机上通行的手感。
                ady > adx && dy <= -vertical -> OverlayActions.launcherRecents(svc)
                // 横扫保留原逻辑：短 = 返回，长 = 回桌面
                adx >= ady && adx >= far && right -> OverlayActions.home(svc)
                adx >= ady && adx >= near && right -> OverlayActions.back(svc)
                // 抬起时位移太小：当作误触，什么都不做
                else -> Unit
            }
        }
    }

    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()
}
