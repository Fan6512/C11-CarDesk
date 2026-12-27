package com.cardesk.launcher.ui.map

import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import com.cardesk.launcher.core.a11y.LeapA11y

/** Optional, read-only window metadata from an *already enabled* system service. No text, actions or grants. */
internal object MapWindowEvidence {
    data class Window(val pkg: String?, val rect: Rect, val type: Int, val focused: Boolean, val layer: Int, val mask: Boolean)
    fun canVerifyHost() = Build.VERSION.SDK_INT >= 30 && LeapA11y.service != null

    @Suppress("DEPRECATION")
    fun onDisplay(id: Int): List<Window>? = runCatching {
        val svc = LeapA11y.service ?: return null
        if (id < 0) return null
        if (Build.VERSION.SDK_INT >= 30) {
            val byDisplay = svc.windowsOnAllDisplays
            try { byDisplay[id]?.map(::metadata)?.sortedByDescending { it.layer } }
            finally { for (i in 0 until byDisplay.size()) byDisplay.valueAt(i).forEach { it.recycle() } }
        } else {
            // Legacy getWindows() is for the default display only, not a substitute for the requested screen.
            if (id != Display.DEFAULT_DISPLAY) return null
            val windows = svc.windows
            try { windows.map(::metadata).sortedByDescending { it.layer } }
            finally { windows.forEach { it.recycle() } }
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun metadata(w: AccessibilityWindowInfo): Window {
        val node = w.root
        val pkg = try { node?.packageName?.toString() } finally { node?.recycle() }
        return Window(pkg, Rect().also(w::getBoundsInScreen), w.type, w.isFocused, w.layer, w.title == "CarDesk 仪表遮罩")
    }
    private fun Window.layer(card: Rect? = null) = MapWindowPolicy.Layer(pkg, type == AccessibilityWindowInfo.TYPE_APPLICATION,
        focused, layer, card != null && Rect.intersects(rect, card), card != null && rect == card, mask, card != null && rect.contains(card))
    fun centerClear(ws: List<Window>?, own: String, map: String, card: Rect) =
        !card.isEmpty && MapWindowPolicy.centerClear(ws?.map { it.layer(card) }, own, map)
    fun instrumentOwner(ws: List<Window>?, own: String, attachedHere: Boolean, area: Rect) =
        MapWindowPolicy.instrumentOwner(ws?.filter { Rect.intersects(it.rect, area) }?.map { it.layer(area) }, own, attachedHere)
    fun visibleCard(ws: List<Window>?, pkg: String, rect: Rect): Boolean {
        val top = ws?.firstOrNull { Rect.intersects(it.rect, rect) } ?: return false
        return top.pkg == pkg && top.rect == rect
    }
    fun foreground(windows: List<Window>?, pkg: String): Boolean {
        val ws = windows ?: return false
        if (ws.any { it.pkg?.contains("carcontrol", ignoreCase = true) == true }) return false
        val focused = ws.firstOrNull { it.focused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return false
        return focused.pkg == pkg && ws.none { it.layer > focused.layer && Rect.intersects(it.rect, focused.rect) }
    }
    fun soleTarget(id: Int, pkg: String): Boolean {
        // A task list alone cannot exclude an IME, a system overlay or another touch recipient.
        val ws = onDisplay(id) ?: return false
        return ws.isNotEmpty() && ws.all { it.pkg == pkg && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    }
}
