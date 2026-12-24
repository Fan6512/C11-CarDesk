package com.cardesk.launcher.ui.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes

/**
 * 快捷面板里的连续量滑杆（屏幕亮度 / 媒体音量，设计稿 v2）。
 *
 * ## 为什么不用 `SeekBar`
 *
 * 车机上要的不是「一条 8px 的轨道 + 系统小圆点」，而是**整张卡都是热区**：
 * 用户在 720/1080 屏上开车时没法瞄着 8px 去拖。这里按下任意位置就跳到那个值，
 * 之后左右拖都跟手 —— 和 [TempDialView] 的「按下即落值」同一套手感。
 *
 * ## 写值时机
 *
 * **松手才回调 [onCommit]**。拖动过程中只改自己的显示值，不写系统：
 * 车机上每改一档音量，功放会「咔」一下；逐帧写会变成一串咔咔声。
 *
 * ## 只读态
 *
 * 被车机接管时（亮度随大灯联动、音量走功放），轨道画成虚线、滑块不画、
 * 数值旁多一个 `›`，点一下走 [onLockedTap]（跳系统设置页）。
 * 这是 Aerial 的 `BrightnessRow` 在「写了不生效」机型上的退让，不能假装能拖。
 *
 * ## 尺寸（设计坐标 1080）
 *
 * `444×132`，padding 26/26，标签 22px，数值 34px 粗体，轨道 10px 高，滑块 r=15。
 */
class LevelSliderView(context: Context) : View(context) {

    /** 图标：亮度（太阳）/ 音量（喇叭）。 */
    enum class Glyph { BRIGHTNESS, VOLUME }

    var palette: Palette = Palettes.night
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 左上角标签（「屏幕亮度」「媒体音量」）。 */
    var label: String = ""
        set(value) { field = value; invalidate() }

    /** 右上角数值（「62%」「12/30」）。 */
    var valueText: String = ""
        set(value) { field = value; invalidate() }

    /** 0…1。 */
    var progress: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field == v) return
            field = v
            invalidate()
        }

    /**
     * 吸附档数（0 = 不吸附）。
     *
     * 亮度 100 档、音量 max 档。吸附放在这一层，拖动时显示的值就是最终会写下去的值，
     * 松手不会有「回弹一格」的观感。
     */
    var snapSteps: Int = 0
        set(value) { field = value.coerceAtLeast(0) }

    /** 只读态（被车机/功放接管）。 */
    var locked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var glyph: Glyph = Glyph.BRIGHTNESS
        set(value) { field = value; invalidate() }

    /** 拖动中（吸附后的）比例变化：标准安卓手感 —— 亮度/音量实时跟着手指走。 */
    var onProgress: ((Float) -> Unit)? = null

    /** 松手时回调最终比例（已吸附）。 */
    var onCommit: ((Float) -> Unit)? = null

    /** 只读态被点了一下。 */
    var onLockedTap: (() -> Unit)? = null

    private var dragging = false

    /**
     * 正在拖（2.0.59，给面板轮询用）。
     *
     * 面板每 700ms 用系统真值刷新一次滑杆。手指还按着的时候刷，
     * 滑块会被拽回系统旧值 —— 表现就是「拖不动 / 拖一下就弹回」。
     * 所以拖动中一律不覆盖 [progress]。
     */
    val isDragging: Boolean get() = dragging

    private val track = RectF()

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintTrack = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintValue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val paintGlyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        strokeCap = Paint.Cap.ROUND
    }
    private val glyphPath = Path()

    private val padH = 26f

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pal = palette
        val dim = locked

        // —— 图标 + 标签
        val iconCx = padH + 11f
        val iconCy = 40f
        drawGlyph(canvas, iconCx, iconCy, if (dim) pal.textFaint else pal.textDim)

        paintText.color = if (dim) pal.textDim else pal.textDim
        paintText.textSize = 22f
        paintText.typeface = Typeface.DEFAULT
        paintText.textAlign = Paint.Align.LEFT
        canvas.drawText(label, iconCx + 22f, iconCy + 8f, paintText)

        // —— 数值（只读态右边留出 › 的位置）
        paintValue.color = if (dim) pal.textDim else pal.text
        paintValue.textSize = 34f
        paintValue.textAlign = Paint.Align.RIGHT
        val valueRight = if (dim) w - padH - 26f else w - padH
        canvas.drawText(valueText, valueRight, 52f, paintValue)
        if (dim) {
            paintText.textSize = 30f
            paintText.color = pal.textDim
            paintText.textAlign = Paint.Align.RIGHT
            canvas.drawText("›", w - padH, 52f, paintText)
        }

        // —— 轨道
        val top = h - 38f
        track.set(padH, top, w - padH, top + 10f)
        paintTrack.color = if (pal.night) 0x33FFFFFF else 0x14101824
        if (dim) {
            // 虚线：明确告诉用户「这里不能拖」
            paintTrack.style = Paint.Style.STROKE
            paintTrack.strokeWidth = 2f
            paintTrack.pathEffect = DashPathEffect(floatArrayOf(8f, 7f), 0f)
            canvas.drawRoundRect(track, 5f, 5f, paintTrack)
            paintTrack.pathEffect = null
            paintTrack.style = Paint.Style.FILL
        } else {
            canvas.drawRoundRect(track, 5f, 5f, paintTrack)
        }

        // —— 已走部分
        val x = track.left + (track.width() * progress)
        if (!dim && progress > 0f) {
            paintFill.color = pal.accent
            canvas.drawRoundRect(
                RectF(track.left, track.top, x.coerceAtLeast(track.left + 10f), track.bottom),
                5f, 5f, paintFill,
            )
        } else if (dim) {
            paintFill.color = pal.textFaint
            canvas.drawRoundRect(
                RectF(track.left, track.top, x.coerceAtLeast(track.left + 10f), track.bottom),
                5f, 5f, paintFill,
            )
        }

        // —— 滑块
        if (!dim) {
            paintDot.color = if (dragging) pal.accent else 0xFFFFFFFF.toInt()
            canvas.drawCircle(x, track.centerY(), if (dragging) 17f else 15f, paintDot)
            paintDot.style = Paint.Style.STROKE
            paintDot.strokeWidth = 3f
            paintDot.color = pal.accent
            canvas.drawCircle(x, track.centerY(), if (dragging) 17f else 15f, paintDot)
            paintDot.style = Paint.Style.FILL
        }
    }

    private fun drawGlyph(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        paintGlyph.color = color
        glyphPath.reset()
        when (glyph) {
            Glyph.BRIGHTNESS -> {
                canvas.drawCircle(cx, cy, 6f, paintGlyph)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val r1 = 10f
                    val r2 = 13f
                    glyphPath.moveTo(cx + (r1 * Math.cos(a)).toFloat(), cy + (r1 * Math.sin(a)).toFloat())
                    glyphPath.lineTo(cx + (r2 * Math.cos(a)).toFloat(), cy + (r2 * Math.sin(a)).toFloat())
                }
                canvas.drawPath(glyphPath, paintGlyph)
            }
            Glyph.VOLUME -> {
                // 喇叭
                glyphPath.moveTo(cx - 12f, cy - 5f)
                glyphPath.lineTo(cx - 6f, cy - 5f)
                glyphPath.lineTo(cx + 1f, cy - 12f)
                glyphPath.lineTo(cx + 1f, cy + 12f)
                glyphPath.lineTo(cx - 6f, cy + 5f)
                glyphPath.lineTo(cx - 12f, cy + 5f)
                glyphPath.close()
                canvas.drawPath(glyphPath, paintGlyph)
                // 两道弧
                glyphPath.reset()
                glyphPath.addArc(RectF(cx + 1f, cy - 7f, cx + 13f, cy + 7f), -55f, 110f)
                canvas.drawPath(glyphPath, paintGlyph)
                glyphPath.reset()
                glyphPath.addArc(RectF(cx + 1f, cy - 11f, cx + 17f, cy + 11f), -50f, 100f)
                canvas.drawPath(glyphPath, paintGlyph)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked) {
            if (event.actionMasked == MotionEvent.ACTION_UP) onLockedTap?.invoke()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                trackTo(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) trackTo(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (event.actionMasked == MotionEvent.ACTION_UP) onCommit?.invoke(progress)
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun trackTo(x: Float) {
        val left = padH
        val right = width.toFloat() - padH
        if (right <= left) return
        var p = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val steps = snapSteps
        if (steps > 1) {
            p = Math.round(p * (steps - 1)) / (steps - 1).toFloat()
        }
        if (p == progress) return
        progress = p
        onProgress?.invoke(p)
    }
}
