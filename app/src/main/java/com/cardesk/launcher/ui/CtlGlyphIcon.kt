package com.cardesk.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.cardesk.launcher.core.CtlGlyph

/**
 * Dock 槽位用的**车控图标位图工厂**（2.0.20）。
 *
 * ## 为什么不做 Drawable 子类
 *
 * Dock 那两颗「+」槽位画的是 `Drawable`（应用图标走的就是这条路，
 * 见 `DockBarView.drawAppIcon`）。要在这里塞自绘矢量图标，最省事、
 * 最不可能动到 Dock 排版的做法就是**先烘成位图**再包成 `BitmapDrawable`：
 * - Dock 的绘制逻辑一行都不用改；
 * - 位图只有 96×96、每槽一张，内存可以忽略；
 * - 线稿在 96px 画布上按 2.2px 等比缩放，缩到 46px 显示仍然是清晰的圆头描边。
 *
 * 颜色由调用方给：全局 Dock 是深色玻璃底，固定用白；桌面里的 Dock 走 `Skin.TEXT`。
 */
internal object CtlGlyphIcon {

    /** 位图边长（px）。Dock 槽位实际显示约 46px，2 倍余量足够。 */
    private const val SIZE_PX = 96

    /** 图标直径占画布的比例（留出描边余量）。 */
    private const val GLYPH_RATIO = 0.66f

    fun drawable(glyph: CtlGlyph, color: Int): Drawable {
        val bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        val size = SIZE_PX * GLYPH_RATIO
        paint.strokeWidth = (size * 0.062f).coerceAtLeast(2.4f)
        CarIcons.draw(canvas, glyph, SIZE_PX / 2f, SIZE_PX / 2f, size, paint)
        return BitmapDrawable(null as android.content.res.Resources?, bitmap)
    }
}
