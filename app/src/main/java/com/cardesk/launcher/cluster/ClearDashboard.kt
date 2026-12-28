package com.cardesk.launcher.cluster

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.vehicle.signal.VehicleSignalHub

// 布局思路参考 C11CarTool rc.8 的留空主题。只绘制两侧文字，不操作原车仪表。
internal object ClearDashboard {
    private var active: Panel? = null

    fun stop() {
        active?.stop()
    }

    fun show(context: Context, display: Display, detailed: Boolean): String {
        val app = context.applicationContext
        if (display.displayId <= 0 || !display.isValid) return "副屏已断开，请刷新"
        if (!Settings.canDrawOverlays(app)) return "请先授予悬浮窗权限"
        if (Prefs(app).instrumentMaskEnabled) return "请先关闭仪表遮罩"
        stop()
        val panel = Panel(app.createDisplayContext(display), display, detailed)
        val params = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0.78f
            title = "CarDesk 仪表主题"
        }
        try {
            panel.manager.addView(panel, params)
        } catch (e: WindowManager.InvalidDisplayException) {
            return "副屏不可用，请刷新"
        } catch (e: WindowManager.BadTokenException) {
            return "系统拒绝在此屏显示悬浮窗"
        } catch (e: SecurityException) {
            return "没有副屏投射权限"
        }
        active = panel
        return "已投到 ${display.name} (ID ${display.displayId})"
    }

    internal fun signals(detailed: Boolean, now: Long): Map<String, Any> = with(VehicleSignalHub) {
        buildMap {
            put("param.detailed", detailed)
            put("vehicle.speedText", speedForDisplay(now) ?: "--")
            put("vehicle.socText", socPercent(now)?.toString() ?: "--")
            if (detailed) {
                put("vehicle.gearText", gearForDisplay(now) ?: "--")
                put("vehicle.evRangeText", rangeEvKm(now)?.toString() ?: "--")
                put("vehicle.avgConsumptionText", avgKwh(now)?.let { "%.1f".format(it) } ?: "--")
                put("vehicle.chargeStatusText", when (charging(now)) {
                    true -> "充电中"
                    false -> "未充电"
                    null -> "--"
                })
            }
        }
    }

    private class Panel(context: Context, val target: Display, detailed: Boolean) :
        Face(context, detailed), DisplayManager.DisplayListener {
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val displays = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            displays.registerDisplayListener(this, handler)
        }

        override fun onDetachedFromWindow() {
            displays.unregisterDisplayListener(this)
            if (active === this) active = null
            super.onDetachedFromWindow()
        }

        fun stop() {
            if (active !== this) return
            manager.removeViewImmediate(this)
            active = null
        }

        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) {
            if (target.displayId == id) stop()
        }
        override fun onDisplayChanged(id: Int) {
            if (target.displayId == id && !target.isValid) stop()
        }
    }

    // 设置预览只共享画面，不创建投屏窗口或注册副屏监听。
    internal open class Face(context: Context, detailed: Boolean) : View(context) {
        var detailed = detailed
            set(value) {
                field = value
                invalidate()
            }

        private val theme = Cpdash(context.assets.open("clear.cpdash.json").bufferedReader().use { it.readText() })

        override fun onDraw(canvas: Canvas) {
            val now = System.currentTimeMillis()
            val data = signals(detailed, now)
            val lane = (width * .14f).toInt()
            val scale = minOf(width / 2048f, height / 768f)
            // Anchor each edge independently even in a wide preview. No JSON can draw outside its lane.
            for (right in listOf(false, true)) {
                val save = canvas.save()
                val left = if (right) width - lane else 0
                canvas.clipRect(left, 0, left + lane, height)
                val center = left + lane / 2f
                canvas.translate(center - scale * (if (right) 1905 else 143), (height - 768 * scale) / 2)
                canvas.scale(scale, scale)
                theme.render(canvas, data, true, now, width = 2048, height = 768)
                canvas.restoreToCount(save)
            }
            postInvalidateDelayed(500)
        }
    }
}
