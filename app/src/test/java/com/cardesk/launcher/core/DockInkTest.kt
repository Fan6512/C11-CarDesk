package com.cardesk.launcher.core

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底栏墨色（2.0.45）：Dock 的线稿色必须跟着**底板合成色**走，不是跟壁纸、更不是写死白。
 *
 * 这一条直接对应实车反馈：日间 + 浅壁纸时状态栏已经转黑字，
 * 而 Dock 还是白线稿压在 73% 白玻璃上，对比度 1.1:1，什么都看不见。
 *
 * 断言口径用 WCAG 对比度（[WallpaperContrast.contrastRatio]）而不是「猜颜色」——
 * 换配色时这条测试仍然有意义。
 */
class DockInkTest {

    /** 日间底板（`Palettes.day.dock`）：73% 白玻璃。 */
    private val dayDock = Palettes.day.dock

    /** 夜间底板（`Palettes.night.dock`）：70% 墨玻璃。 */
    private val nightDock = Palettes.night.dock

    @Test
    fun `日间底板上应选深字_浅壁纸`() {
        val ink = WallpaperContrast.inkOverSurface(dayDock, 0xFFF3F7FA.toInt(), themeNight = false)
        assertTrue(
            "日间 + 浅壁纸：选中的墨色必须偏暗（实际 luma=${WallpaperContrast.luma(ink.text)}）",
            WallpaperContrast.luma(ink.text) < 128,
        )
        assertTrue(
            "白线稿压在浅色底上对比度只有约 1.1:1，这里必须达到 4.5:1",
            WallpaperContrast.contrastRatio(ink.text, 0xFFF5F7FA.toInt()) >= 4.5,
        )
    }

    @Test
    fun `日间底板上仍应选深字_暗壁纸`() {
        // 关键：日间底板 73% 白，即使壁纸接近纯黑，合成后仍是浅灰（约 186），
        // 所以极性**不该**跟着壁纸翻成浅字 —— 这正是「照抄状态栏」会踩的坑。
        val ink = WallpaperContrast.inkOverSurface(dayDock, 0xFF000000.toInt(), themeNight = false)
        assertTrue(
            "日间 + 暗壁纸：底板合成后仍是浅色，应继续用深字（实际 luma=${WallpaperContrast.luma(ink.text)}）",
            WallpaperContrast.luma(ink.text) < 128,
        )
    }

    @Test
    fun `夜间底板上应选浅字_亮壁纸`() {
        val ink = WallpaperContrast.inkOverSurface(nightDock, 0xFFF3F7FA.toInt(), themeNight = true)
        assertTrue(
            "夜间 + 亮壁纸：底板合成后仍偏暗，应继续用浅字（实际 luma=${WallpaperContrast.luma(ink.text)}）",
            WallpaperContrast.luma(ink.text) > 128,
        )
    }

    @Test
    fun `底板调成很透且壁纸暗时应翻成浅字`() {
        // 通透极简样式可以底板透明度调很低；那时壁纸真的会透上来，墨色要跟着翻。
        val ink = WallpaperContrast.inkOverSurface(
            nightDock,
            0xFF101418.toInt(),
            themeNight = true,
            opacity = 0,
        )
        assertTrue(
            "完全没有底板时，墨色必须按壁纸来（实际 luma=${WallpaperContrast.luma(ink.text)}）",
            WallpaperContrast.luma(ink.text) > 128,
        )
    }

    @Test
    fun `壁纸未知时跟着主题走`() {
        val day = WallpaperContrast.inkOverSurface(dayDock, null, themeNight = false)
        val night = WallpaperContrast.inkOverSurface(nightDock, null, themeNight = true)
        assertTrue("日间兜底必须是深字", WallpaperContrast.luma(day.text) < 128)
        assertTrue("夜间兜底必须是浅字", WallpaperContrast.luma(night.text) > 128)
    }

    @Test
    fun `与旧写死白相比_日间对比度必须显著提升`() {
        val white = 0xFFFFFFFF.toInt()
        val ink = WallpaperContrast.inkOverSurface(dayDock, 0xFFF3F7FA.toInt(), themeNight = false)
        val before = WallpaperContrast.contrastRatio(white, 0xFFF5F7FA.toInt())
        val after = WallpaperContrast.contrastRatio(ink.text, 0xFFF5F7FA.toInt())
        assertTrue(
            "旧画法（纯白）对比度 ${"%.2f".format(before)}:1，新画法 ${"%.2f".format(after)}:1 —— 没有变好就没修到点上",
            after > before * 3,
        )
    }
}
