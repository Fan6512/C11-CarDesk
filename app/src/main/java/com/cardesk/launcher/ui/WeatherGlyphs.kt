package com.cardesk.launcher.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * 天气图标（自绘）。
 *
 * 第四轮起**场景页天气卡**与**桌面状态栏**共用这一份实现：
 * 之前只有 `ScenePage.drawWeatherIcon` 一份私有方法，
 * 状态栏要显示天气就得再画一遍，容易两边对不上。
 *
 * 图形语义（都是 24×24 视觉框内）：
 *
 * | 天气文案包含 | 图标 |
 * | --- | --- |
 * | `雷` | 闪电 |
 * | `雪` | 三点雪花 |
 * | `雨` | 云 + 两道雨线 |
 * | `雾` / `霾` / `沙` | 三条横线 |
 * | `晴` | 太阳（圆 + 8 道光芒） |
 * | 其它 | 云（弧线） |
 */
object WeatherGlyphs {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tmp = RectF()

    /**
     * 某种天气图形相对名义中心的**墨迹偏置**（正 = 墨迹中心比 cy 低，对齐车友版 2026-12-14）。
     *
     * 这些图形画的时候都以 cy 当名义中心，实际墨迹却各有偏置：云朵只画了上面那道弧
     * （墨迹中心 −5.7）、雨线拖到下方（+0.5）、三条雾线整体偏下（+1）、
     * 雪花三点上二下一（+0.5）。混在「时间 / 连接图标 / 城市」这一行里，
     * 换一种天气图标就会看到它上下跳。
     *
     * 现在每种图形先按自己的偏置把**墨迹中心**压到 cy 再画，
     * 与连接图标（按墨迹框中心对齐）同一套口径。
     */
    private fun inkCenterShift(sky: String): Float = when {
        sky.contains("雷") -> 0f
        sky.contains("雪") -> 0.5f
        sky.contains("雨") -> 0.5f
        sky.contains("雾") || sky.contains("霾") || sky.contains("沙") -> 1f
        sky.contains("晴") -> 0f
        else -> -5.7f
    }

    /**
     * 画一个天气图标（墨迹中心对齐 cy）。
     *
     * @param cx 图标中心 x
     * @param cy 图标**墨迹**的垂直中心 y
     * @param sky 天气文案（`WeatherDesk.KEY_SKY`）
     * @param tint 图标颜色（一般跟文字同色）
     * @param strokeWidth 描边宽度（设计 px）
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, sky: String, tint: Int, strokeWidth: Float = 2f) {
        stroke.color = tint
        stroke.strokeWidth = strokeWidth
        fill.color = tint
        // 把墨迹中心补偿到 cy：见 [inkCenterShift]。
        val y = cy - inkCenterShift(sky)
        when {
            sky.contains("雷") -> {
                val p = Path().apply {
                    moveTo(cx + 2f, y - 9f)
                    lineTo(cx - 5f, y + 1f)
                    lineTo(cx + 1f, y + 1f)
                    lineTo(cx - 2f, y + 9f)
                    lineTo(cx + 6f, y - 2f)
                    lineTo(cx, y - 2f)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            sky.contains("雪") -> {
                canvas.drawCircle(cx - 5f, y - 4f, 1.8f, fill)
                canvas.drawCircle(cx + 5f, y - 4f, 1.8f, fill)
                canvas.drawCircle(cx, y + 5f, 1.8f, fill)
            }
            sky.contains("雨") -> {
                canvas.drawArc(RectF(cx - 9f, y - 9f, cx + 9f, y + 5f), 200f, 140f, false, stroke)
                canvas.drawLine(cx - 4f, y + 6f, cx - 6f, y + 10f, stroke)
                canvas.drawLine(cx + 2f, y + 6f, cx, y + 10f, stroke)
            }
            sky.contains("雾") || sky.contains("霾") || sky.contains("沙") -> {
                canvas.drawLine(cx - 9f, y - 4f, cx + 9f, y - 4f, stroke)
                canvas.drawLine(cx - 7f, y + 1f, cx + 9f, y + 1f, stroke)
                canvas.drawLine(cx - 9f, y + 6f, cx + 7f, y + 6f, stroke)
            }
            sky.contains("晴") -> {
                canvas.drawCircle(cx, y, 5.5f, stroke)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    canvas.drawLine(
                        cx + (Math.cos(a) * 8f).toFloat(), y + (Math.sin(a) * 8f).toFloat(),
                        cx + (Math.cos(a) * 11f).toFloat(), y + (Math.sin(a) * 11f).toFloat(),
                        stroke,
                    )
                }
            }
            else -> {
                tmp.set(cx - 9f, y - 8f, cx + 9f, y + 6f)
                canvas.drawArc(tmp, 200f, 140f, false, stroke)
            }
        }
    }
}
