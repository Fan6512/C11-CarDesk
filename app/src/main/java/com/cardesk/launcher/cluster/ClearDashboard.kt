package com.cardesk.launcher.cluster

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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

    internal fun fields(detailed: Boolean, now: Long, field: (Boolean, Float, String, String, Float) -> Unit) {
        with(VehicleSignalHub) {
            field(false, 0.50f, speedForDisplay(now) ?: "--", "km/h", 0.48f)
            field(true, 0.50f, socPercent(now)?.toString() ?: "--", "电量 %", 0.40f)
            if (detailed) {
                field(false, 0.24f, gearForDisplay(now) ?: "--", "挡位", 0.22f)
                field(true, 0.24f, rangeEvKm(now)?.toString() ?: "--", "纯电续航 km", 0.22f)
                field(false, 0.76f, avgKwh(now)?.let { "%.1f".format(it) } ?: "--", "kWh/100km", 0.22f)
                field(true, 0.76f, when (charging(now)) {
                    true -> "充电中"
                    false -> "未充电"
                    null -> "--"
                }, "充电状态", 0.20f)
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

        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        private val accent = Color.rgb(89, 235, 214)

        override fun onDraw(canvas: Canvas) {
            val now = System.currentTimeMillis()
            val lane = width * 0.14f
            val unit = minOf(lane, height * 0.42f)
            fun field(right: Boolean, y: Float, value: String, label: String, size: Float) {
                val x = if (right) width - lane else 0f
                canvas.save()
                canvas.clipRect(x, 0f, x + lane, height.toFloat())
                ink.isFakeBoldText = true
                ink.textSize = unit * size
                ink.textSize *= minOf(1f, lane * 0.88f / ink.measureText(value))
                ink.color = Color.WHITE
                canvas.drawText(value, x + lane / 2, height * y, ink)
                ink.isFakeBoldText = false
                ink.textSize = unit * 0.105f
                ink.color = accent
                canvas.drawText(label, x + lane / 2, height * y + unit * 0.16f, ink)
                canvas.restore()
            }
            fields(detailed, now, ::field)
            postInvalidateDelayed(500)
        }
    }
}
