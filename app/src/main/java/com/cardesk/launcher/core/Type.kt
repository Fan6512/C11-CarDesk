package com.cardesk.launcher.core

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.TextView

/**
 * 字体与字号规范（设计规范 v3）。
 *
 * ## 一句话
 *
 * 拉丁与数字走 Archivo（可变字重，400/500 两档），汉字走 ROM 自带黑体；
 * 字号收敛到七档 [S1]…[S7]，相邻至少差 18%，层级一眼分得开。
 *
 * ## 为什么是七档
 *
 * 改造前代码里出现 9、10、11、12、13、14、15、17、18、19、20、21、22、
 * 24、25、26、27、30、32、34、38、39、44、70、88、96 —— 二十六档，
 * 相邻两档常常只差 1px，视觉层级全部塌掉。
 *
 * 现在只保留七档，任何「手痒加一档」的写法都应当先问：它和相邻档差 18% 了吗？
 */
object Type {

    /** 辅助说明 / 单位 / 时间戳。 */
    const val S1 = 14f

    /** 正文 / 设置条目 / 列表主文字。 */
    const val S2 = 18f

    /** 卡片标题 / 按钮 / 导航项。 */
    const val S3 = 22f

    /** 大标题 / 主数值。 */
    const val S4 = 26f

    /** 关键数字 / 温度 / 行程数值。 */
    const val S5 = 34f

    /** 超大字 / 时钟分钟级。 */
    const val S6 = 56f

    /** 时钟 / 大数字焦点。 */
    const val S7 = 88f

    /** 把任意字号吸附到最近的一档（用于归并历史散落值）。 */
    fun snap(px: Float): Float = when {
        px <= 15f -> S1
        px <= 19f -> S2
        px <= 23f -> S3
        px <= 29f -> S4
        px <= 43f -> S5
        px <= 70f -> S6
        else -> S7
    }

    /**
     * Archivo 字体。latin 子集，只覆盖拉丁字母与数字；汉字回落系统黑体。
     *
     * 可变字重 `wght` 400…700，这里只取 400 与 500 两档——层级交给字号与墨色，
     * 不用加粗去强调（一旦所有东西都加粗，就等于什么都没强调）。
     */
    object Typo {

        private var cachedRegular: Typeface? = null
        private var cachedMedium: Typeface? = null

        private fun ensure(ctx: Context) {
            if (cachedRegular != null) return
            try {
                val tf = Typeface.createFromAsset(ctx.assets, "fonts/Archivo-var.ttf")
                cachedRegular = Typeface.create(tf, Typeface.NORMAL)
                cachedMedium = Typeface.create(tf, Typeface.NORMAL, false).let { base ->
                    // minSdk 26，可变字重直接调 wght 轴到 500
                    try {
                        Typeface.create(base, 500, false)
                    } catch (_: Throwable) {
                        base
                    }
                }
            } catch (_: Throwable) {
                // 字体加载失败时回落系统字体，不让整个界面崩掉
                cachedRegular = Typeface.DEFAULT
                cachedMedium = Typeface.DEFAULT
            }
        }

        /** 拉丁/数字常规体（400）。 */
        fun regular(ctx: Context): Typeface {
            ensure(ctx)
            return cachedRegular ?: Typeface.DEFAULT
        }

        /** 拉丁/数字中等（500）。 */
        fun medium(ctx: Context): Typeface {
            ensure(ctx)
            return cachedMedium ?: Typeface.DEFAULT
        }
    }

    /** 给 [TextView] 应用 Archivo（不改变字号与颜色）。 */
    fun applyLatin(tv: TextView, weight: Int = 500) {
        tv.typeface = if (weight >= 500) {
            Typo.medium(tv.context)
        } else {
            Typo.regular(tv.context)
        }
    }

    /** 给 [Paint]（Canvas 直绘）应用 Archivo。 */
    fun applyLatin(ctx: Context, p: Paint, weight: Int = 500) {
        p.typeface = if (weight >= 500) {
            Typo.medium(ctx)
        } else {
            Typo.regular(ctx)
        }
    }
}
