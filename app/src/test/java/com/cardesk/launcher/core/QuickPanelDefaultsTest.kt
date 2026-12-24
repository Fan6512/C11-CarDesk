package com.cardesk.launcher.core

import com.cardesk.launcher.core.display.BrightnessControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快捷面板（第 276 轮）的**纯逻辑**回归。
 *
 * 只测不依赖 Android 运行时的部分：默认清单是否对得上真实车控、采样倍数、
 * 亮度百分比换算。面板的 UI 与真机可控性靠上车验证，这里守住「别把 id 拼错、
 * 别把 3000px 的图原样解码」这两类会静默出错的点。
 */
class QuickPanelDefaultsTest {

    @Test
    fun `默认八控全部是真实存在的车控`() {
        val unknown = QuickPanelStore.DEFAULT_CONTROLS.filter { SceneQuickControls.defOf(it) == null }
        assertTrue("有不存在的车控 id：$unknown", unknown.isEmpty())
    }

    @Test
    fun `默认六胶囊全部是真实存在的车控`() {
        val unknown = QuickPanelStore.DEFAULT_PILLS.filter { SceneQuickControls.defOf(it) == null }
        assertTrue("有不存在的胶囊 id：$unknown", unknown.isEmpty())
    }

    @Test
    fun `默认八控互不重复且在上下限之间`() {
        val ids = QuickPanelStore.DEFAULT_CONTROLS
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.size in QuickPanelStore.MIN_CONTROLS..QuickPanelStore.MAX_CONTROLS)
    }

    @Test
    fun `默认信息项数量在上下限之间`() {
        val infos = QuickPanelStore.DEFAULT_INFOS
        assertTrue(infos.size in QuickPanelStore.MIN_INFOS..QuickPanelStore.MAX_INFOS)
        assertEquals(infos.size, infos.distinct().size)
    }

    @Test
    fun `面板只做亮度与音量两张滑杆`() {
        assertEquals(
            listOf(QuickPanelStore.SliderSpec.BRIGHTNESS, QuickPanelStore.SliderSpec.VOLUME),
            QuickPanelStore.DEFAULT_SLIDERS,
        )
    }

    @Test
    fun `信息项 id 与 labels 全表可反查`() {
        for (spec in QuickPanelStore.ALL_INFOS) {
            assertNotNull("反查不到 ${spec.id}", QuickPanelStore.InfoSpec.of(spec.id))
            assertTrue("${spec.id} 没有标签", spec.label.isNotEmpty())
        }
    }

    @Test
    fun `3000px 长边按 2 倍采样落在 2048 以内`() {
        assertEquals(2, CarImageStore.sampleSizeFor(3000, 2000, 2048))
        // 4000 → 2000（2 倍）；8000 → 2000（4 倍）
        assertEquals(2, CarImageStore.sampleSizeFor(4000, 3000, 2048))
        assertEquals(4, CarImageStore.sampleSizeFor(8000, 6000, 2048))
        // 本来就不超过上限的图不缩
        assertEquals(1, CarImageStore.sampleSizeFor(1024, 768, 2048))
        assertEquals(1, CarImageStore.sampleSizeFor(2048, 1000, 2048))
    }

    @Test
    fun `亮度百分比与原始值来回换算`() {
        assertEquals(100, BrightnessControl.rawToPercent(255))
        assertEquals(1, BrightnessControl.rawToPercent(0))
        assertEquals(1, BrightnessControl.rawToPercent(3))
        assertEquals(255, BrightnessControl.percentToRaw(100))
        // 1% 不能被换算成熄屏档
        assertTrue(BrightnessControl.percentToRaw(1) >= 3)

        for (p in BrightnessControl.MIN_PERCENT..BrightnessControl.MAX_PERCENT) {
            val raw = BrightnessControl.percentToRaw(p)
            val back = BrightnessControl.rawToPercent(raw)
            assertTrue("$p% → $raw → $back% 偏差过大", kotlin.math.abs(back - p) <= 1)
        }
    }
}
