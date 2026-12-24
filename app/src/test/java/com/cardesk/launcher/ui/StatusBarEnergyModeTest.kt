package com.cardesk.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import com.cardesk.launcher.MainActivity
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.ui.shell.ShellStatusBar
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 第三百五十二轮：状态栏那一格从「● 待命」换成**能量模式**（极限纯电 / 纯电优先 / 燃油优先）。
 *
 * 增程车的能量模式标签是 **4 个字**（原来驾驶模式的「舒适」只有 2 个），
 * 比老文案宽一倍 —— 这一格又是左段最后一项，最容易越过屏幕中线
 * （原来的翻页点中心 x≈888；第三百五十三轮圆点已移除，但这条中线仍是
 * 左段不该越过的界线）。所以这里量两件不靠肉眼的事：
 *
 * 1. 整组（圆点 + 文案 + 命中区内边距）的右边界离翻页点还有余量；
 * 2. 4 字标签的命中区确实比 2 字的宽（说明文案真的按字数排开了，不是被截断）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusBarEnergyModeTest {

    @After
    fun 还原全局状态() {
        // ⚠️ `Skin` 是全局单例，不还原会漏给别的用例。
        Skin.apply(Palettes.night)
        Skin.setBackdrop(null, null)
        Glass.publish(null)
    }

    /** 原翻页点中心（第三百五十三轮圆点已移除）：左段不该越过的屏幕中线。 */
    private val CENTER_SAFE_X = 888f

    private fun render(label: String): ShellStatusBar {
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        Skin.apply(Palettes.day)
        Skin.setBackdrop(null, null)
        val bar = ShellStatusBar(act)
        bar.clockText = "16:50"
        bar.fuelPercent = 62
        // 电量 / 油量 / 续航 / 挡位 / 功率都给满，左段取「最宽」的那种排布
        // （2026-12-12 第二轮：续航 `693km` / `468km` 回到能量组里，这里按最宽读数排）
        bar.rangeKm = 468
        bar.fuelRangeKm = 693
        bar.socPercent = 62
        bar.gear = "P"
        bar.powerKw = 12.4f
        bar.assistText = label
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        bar.layout(0, 0, 1920, 1080)
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        Glass.publish(null)
        bar.draw(Canvas(bmp))
        return bar
    }

    /** 命中区（= 圆点 + 文案 + 左右各 [ShellStatusBar.DRIVE_PAD]）。 */
    private fun assistRect(bar: ShellStatusBar): RectF {
        val f = ShellStatusBar::class.java.getDeclaredField("assistRect")
        f.isAccessible = true
        return f.get(bar) as RectF
    }

    @Test
    fun 三种能量模式都排得下且不越过中线() {
        for (label in listOf("极限纯电", "纯电优先", "燃油优先")) {
            val r = assistRect(render(label))
            assertTrue(
                "$label：状态栏左段右边界 ${r.right} 已经越过中线（$CENTER_SAFE_X）",
                r.right < CENTER_SAFE_X - 40f,
            )
            assertTrue("$label：命中区宽度异常（${r.width()}）", r.width() > 40f)
        }
    }

    @Test
    fun 四字能量模式比两字驾驶模式更宽() {
        val two = assistRect(render("舒适"))
        val four = assistRect(render("极限纯电"))
        assertTrue(
            "四字标签（${four.width()}）应当比两字标签（${two.width()}）更宽 —— " +
                "否则说明文案被截断了",
            four.width() > two.width(),
        )
    }
}
