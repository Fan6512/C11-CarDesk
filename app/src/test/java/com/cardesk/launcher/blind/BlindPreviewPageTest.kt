package com.cardesk.launcher.blind

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.ui.SettingsOverlay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real settings deep-link and click route, with plain Application: no MainActivity/vehicle startup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land", application = Application::class)
class BlindPreviewPageTest {
    private fun find(root: View, exact: String): TextView? {
        if (root is TextView && root.text.toString() == exact) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), exact)?.let { return it }
        return null
    }

    private fun tap(root: View, exact: String) {
        var target: View = requireNotNull(find(root, exact)) { "Missing: $exact" }
        while (!target.isClickable && target.parent is View) target = target.parent as View
        assertTrue("clickable: $exact", target.isEnabled && target.isClickable)
        assertTrue(target.performClick())
    }

    private fun assertActionGaps(root: View) {
        var count = 0
        fun walk(view: View) {
            if (view.tag === SettingsOverlay.ACTION_BUTTON_MARK) {
                val margins = view.layoutParams as ViewGroup.MarginLayoutParams
                assertTrue("Action button needs bottom gap: ${(view as TextView).text}", margins.bottomMargin > 0)
                count++
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(root)
        // Existing permission centre action plus four preview quick items; assertion must not be vacuous.
        assertTrue("Expected the preview's marked actions", count >= 5)
    }

    @Test
    fun `desktop page never enables runtime and only explicit save persists video preview`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = Prefs(context)
        prefs.setStringValue(BlindPreviewSettings.PREF_KEY, "")
        val overlay = SettingsOverlay(context, prefs, Palettes.night)
        overlay.showPageKey("blind")
        overlay.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, 1920, 1080)
        assertFalse(requireNotNull(find(overlay, "启用补盲（未接通）")).isEnabled)
        assertFalse(requireNotNull(find(overlay, "左右常显（未接通）")).isEnabled)
        assertNotNull(find(overlay, "仪表屏设置  · 待接入"))
        assertActionGaps(overlay)
        assertEquals("", prefs.stringValue(BlindPreviewSettings.PREF_KEY, ""))

        tap(overlay, "视频来源与画质  ›")
        assertNotNull(find(overlay, "自动匹配：待核实；仅协议候选，未接通。手动选择仅为预览偏好。"))
        assertNotNull(find(overlay, "实际视频来源：未核实"))
        assertActionGaps(overlay)
        tap(overlay, "原车侧视推流")
        assertEquals("", prefs.stringValue(BlindPreviewSettings.PREF_KEY, ""))
        tap(overlay, "返回")
        assertEquals("", prefs.stringValue(BlindPreviewSettings.PREF_KEY, ""))

        tap(overlay, "视频来源与画质  ›")
        tap(overlay, "原车环影读取")
        tap(overlay, "保存设置（预览）")
        assertEquals(BlindPreviewSettings.Source.RING,
            BlindPreviewSettings.decode(prefs.stringValue(BlindPreviewSettings.PREF_KEY, "")).source)
        tap(overlay, "视频来源与画质  ›")
        tap(overlay, "恢复默认设置")
        tap(overlay, "返回")
        assertEquals(BlindPreviewSettings.Source.RING,
            BlindPreviewSettings.decode(prefs.stringValue(BlindPreviewSettings.PREF_KEY, "")).source)

        tap(overlay, "左右窗口设置  ›")
        assertNotNull(find(overlay, "左侧窗口"))
        assertNotNull(find(overlay, "右侧窗口"))
        assertNotNull(find(overlay, "播放合成视频演示（非实时）"))
        assertNotNull(find(overlay, "仅合成色条演示 · 不读取摄像头"))
        assertActionGaps(overlay)
        // With unattached Robolectric view no native decoder can start; opening preview still does not
        // persist configuration or enable runtime. Teardown must remove it with the dialog.
        tap(overlay,"播放合成视频演示（非实时）")
        assertNotNull(find(overlay,"正在准备合成视频 · 非实时"))
        overlay.showPageKey("blind") // page teardown cancels the dialog
        assertNull(find(overlay, "保存设置（预览）"))
        tap(overlay, "视频来源与画质  ›")
        tap(overlay, "恢复默认设置")
        tap(overlay, "保存设置（预览）")
        assertEquals(BlindPreviewSettings.Source.AUTO,
            BlindPreviewSettings.decode(prefs.stringValue(BlindPreviewSettings.PREF_KEY, "")).source)
        assertFalse(requireNotNull(find(overlay, "启用补盲（未接通）")).isEnabled)
        prefs.setStringValue(BlindPreviewSettings.PREF_KEY, "")
    }
}
