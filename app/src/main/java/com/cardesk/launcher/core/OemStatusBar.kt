package com.cardesk.launcher.core

import android.content.Context

/**
 * 原车状态栏的高度（设计 px，1920×1080 下 1:1）。
 *
 * ## 为什么需要单独一层
 *
 * 打开「用原车的状态栏与 Dock」（[Prefs.oemBars]）之后，我们自己的状态栏收了，
 * 原车那条（LPSysUI 画的）**画在我们窗口之上**。桌面的排版仍按 1920×1080 设计稿走，
 * 所以内容必须自己往下让——让多少要精确等于那条栏的高度，否则
 * 「地图卡片顶边被切一条」「日期那行压在栏底下」就会同时出现。
 *
 * ## 取值顺序
 *
 * 1. [Prefs.oemStatusBarPx]（设置页里手调的值，> 0 时优先）——现场校正用；
 * 2. 系统资源 `android:dimen/status_bar_height`——零跑这台车机实测 78px；
 * 3. 都拿不到时用 [FALLBACK_PX]。
 *
 * 注意这是**物理像素**：车机 `densityDpi=160`，所以 px == dp，和设计稿同口径。
 */
object OemStatusBar {

    /** 兜底值：按 1920×1080 截图实测（栏底正好在 y=78 那条线上）。 */
    const val FALLBACK_PX = 78

    /** 合理区间：太小（状态栏高度读成 24 之类）会压住内容，太大（读成屏幕高）会把整页顶飞。 */
    private const val MIN_PX = 40
    private const val MAX_PX = 200

    /** 内容与状态栏之间至少留的空隙（设计 px）。 */
    const val GAP_PX = 6

    /** 原车状态栏实际占的高度（设计 px）。 */
    fun heightPx(context: Context): Int {
        val override = runCatching { Prefs(context).oemStatusBarPx }.getOrDefault(0)
        if (override > 0) return override.coerceIn(MIN_PX, MAX_PX)
        return measuredPx(context).coerceIn(MIN_PX, MAX_PX)
    }

    /** 系统报的状态栏高度（不做覆盖值判断，设置页里用来显示「实测值」）。 */
    fun measuredPx(context: Context): Int {
        val fromRes = runCatching {
            val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) context.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        if (fromRes in MIN_PX..MAX_PX) return fromRes
        return FALLBACK_PX
    }

    /**
     * 内容顶部要让开的距离（状态栏高度 + 空隙）。
     *
     * 调用方再和自己的最小留白取 max —— 例如导航页本来就有 68，
     * 状态栏只有 78 时取 84，不会出现「比原来还靠上」。
     */
    fun contentTop(context: Context): Int = heightPx(context) + GAP_PX
}
