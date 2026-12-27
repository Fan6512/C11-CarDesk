package com.cardesk.launcher.blind

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.diagnostics.LocalCapabilities
import com.cardesk.launcher.ui.SettingsOverlay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Plain Application settings route: no real vehicle, native capture or permission prompting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="w1920dp-h1080dp-land",application=Application::class)
class LocalCapabilityPageTest {
    private fun find(root: View,value: String): TextView? {
        if (root is TextView && root.text.toString() == value) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i),value)?.let { return it }
        return null
    }
    @Test
    fun `global page opens unread and only explicit copy after a current snapshot is allowed`() {
        val context = RuntimeEnvironment.getApplication()
        val overlay = SettingsOverlay(context,Prefs(context),Palettes.night)
        overlay.showPageKey("localcapability")
        overlay.measure(View.MeasureSpec.makeMeasureSpec(1920,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(1080,View.MeasureSpec.EXACTLY))
        overlay.layout(0,0,1920,1080)
        assertNotNull(find(overlay,"本机能力与诊断")); assertNotNull(find(overlay,"尚未读取"))
        assertNotNull(find(overlay,"目标 C11 · 本机待核实"))
        assertNotNull(find(overlay,"原厂环影 · 共享视频接口")); assertNotNull(find(overlay,"侧视推流 · 共享视频接口"))
        assertNotNull(find(overlay,"ADB 调试")); assertNotNull(find(overlay,"系统诊断")); assertNotNull(find(overlay,"诊断日志"))
        val button = requireNotNull(find(overlay,"读取本机信息")); assertTrue(button.isEnabled && button.isClickable)
        val copy = requireNotNull(find(overlay,"复制脱敏信息")); assertFalse(copy.isEnabled)
        assertTrue((button.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin>0)
        assertTrue((copy.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin>0)
        assertNull(LocalCapabilities.owner.current()) // no background probes on page entry
        // No attached real activity: even synthetic click cannot read or copy. No system grant or IPC runs.
        button.performClick(); assertNull(LocalCapabilities.owner.current()); assertFalse(copy.isEnabled)
        overlay.showPageKey("blind"); assertNull(LocalCapabilities.owner.current())
        assertFalse(requireNotNull(find(overlay,"启用补盲（未接通）")).isEnabled)
        overlay.showPageKey("localcapability"); assertNotNull(find(overlay,"尚未读取")); assertNull(LocalCapabilities.owner.current())
        overlay.showPageKey("boot")
    }
}
