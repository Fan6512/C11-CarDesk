package com.cardesk.launcher.blind

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.diagnostics.LocalCapabilities
import com.cardesk.launcher.ui.SettingsOverlay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Actual Android View/MediaCodec acceptance in a new isolated API 28 AVD only.
 * No original APK/source, launcher startup, vehicle operations, permissions or HOME selection.
 * Native View click callbacks are exercised; this is not physical touchscreen/vehicle validation.
 */
@RunWith(AndroidJUnit4::class)
class BlindDevAcceptanceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val context get() = instr.targetContext

    private fun <T> main(block: () -> T): T {
        var result: Result<T>? = null
        instr.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }
    private fun nodes(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(nodes(root.getChildAt(i)))
    }
    private fun find(root: View, exact: String): TextView? = nodes(root).filterIsInstance<TextView>()
        .firstOrNull { it.text.toString() == exact }

    private fun tap(root: View, exact: String) = main {
        val labels = nodes(root).filterIsInstance<TextView>().filter { it.text.toString() == exact }.toList()
        var target: View? = labels.firstOrNull { it.isEnabled && it.isClickable }
        if (target == null) for (label in labels) {
            var item: View = label
            while (!item.isClickable && item.parent is View && item !== root) item = item.parent as View
            if (item !== root && item.isClickable && item.isEnabled) { target = item; break }
        }
        val button = requireNotNull(target) { "Missing enabled clickable control: $exact" }
        assertTrue(button.isAttachedToWindow)
        button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
        assertTrue("Native click failed: $exact", button.performClick())
    }
    private fun until(description: String, timeout: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        fail("Timed out: $description")
    }
    private fun assertIsolatedEmulator() {
        check(context.packageName == "com.cardesk.launcher.devvalidation")
        check(Build.VERSION.SDK_INT == 28 && "x86_64" in Build.SUPPORTED_ABIS &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Process.myUid() != 1000)
    }
    private fun launch(): Pair<Activity, SettingsOverlay> {
        assertIsolatedEmulator()
        val activity = instr.startActivitySync(Intent().setClassName(context.packageName,
            "com.cardesk.launcher.DevSettingsAcceptanceActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        until("real attached/focused settings window") { main {
            !activity.isFinishing && activity.hasWindowFocus() &&
                nodes(activity.window.decorView).any { it is SettingsOverlay && it.isAttachedToWindow && it.width > 0 }
        } }
        return activity to main { nodes(activity.window.decorView).filterIsInstance<SettingsOverlay>().single() }
    }
    private fun close(activity: Activity) {
        main { activity.finish() }
        until("activity finished") { main { activity.isDestroyed } }
    }
    private fun assertRuntimeDisabled(root: View) = main {
        assertFalse(requireNotNull(find(root, "启用补盲（未接通）")).isEnabled)
        assertFalse(requireNotNull(find(root, "左右常显（未接通）")).isEnabled)
        assertNotNull(find(root, "仪表屏设置  · 待接入"))
    }
    private fun startPreview(root: View): TextureView {
        tap(root, "左右窗口设置  ›")
        assertNotNull(main { find(root, "仅合成色条演示 · 不读取摄像头") })
        tap(root, "播放合成视频演示（非实时）")
        until("real demonstration texture available") { main {
            nodes(root).filterIsInstance<TextureView>().singleOrNull()?.let {
                it.isAvailable && it.isAttachedToWindow && it.width > 0 && it.height > 0
            } == true
        } }
        return main { nodes(root).filterIsInstance<TextureView>().single() }
    }
    private fun assertCompleted(root: View, texture: TextureView, writeEvidence: Boolean) {
        until("MediaCodec decoded and released fixed synthetic clip", 16_000) { main {
            find(root, "合成演示完成 · 非实时 / 静态末帧") != null
        } }
        val bitmap = main {
            assertTrue(texture.isAttachedToWindow && texture.isAvailable && texture.alpha == 1f)
            texture.requestRectangleOnScreen(Rect(0,0,texture.width,texture.height),true)
            requireNotNull(texture.getBitmap(240,192))
        }
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            var coloured = 0
            val buckets = mutableSetOf<Int>()
            for (p in pixels) {
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                if (maxOf(r,g,b)-minOf(r,g,b) > 45 && Color.alpha(p) >= 200) {
                    coloured++
                    buckets += (r/64)*16+(g/64)*4+b/64
                }
            }
            assertTrue("Actual TextureView must contain multiple chromatic decoded pixels, not a black placeholder",
                coloured > 100 && buckets.size >= 3)
            if (writeEvidence) File(context.filesDir,"blind-dev-synthetic-preview.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { bitmap.recycle() }
    }

    @Test
    fun settingsDiagnosticsNativeSyntheticPlaybackAndCleanup() {
        assertIsolatedEmulator() // before even touching test preferences
        val prefs = Prefs(context)
        prefs.setStringValue(BlindPreviewSettings.PREF_KEY, "")
        var activity: Activity? = null
        try {
            val first = launch()
            activity = first.first
            val root = first.second
            tap(root, "本机能力与诊断")
            assertNull(LocalCapabilities.owner.current())
            assertFalse(main { requireNotNull(find(root, "复制脱敏信息")).isEnabled })
            tap(root, "读取本机信息")
            until("actual public diagnostic collection") { main {
                find(root, "已读取 · 非授权结果") != null && LocalCapabilities.owner.current() != null
            } }
            assertTrue(requireNotNull(LocalCapabilities.owner.current()).sdk == 28)
            tap(root, "复制脱敏信息")
            val copy = main {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .primaryClip?.getItemAt(0)?.text?.toString()
            }
            assertTrue(requireNotNull(copy).contains("目标车型 C11 · 本机待核实"))
            assertTrue(copy.contains("原厂环影共享接口: 待核实"))
            assertTrue(copy.contains("侧视推流共享接口: 待核实"))
            tap(root, "盲区补盲")
            assertNull(LocalCapabilities.owner.current())
            assertRuntimeDisabled(root)
            tap(root, "视频来源与画质  ›")
            tap(root, "原车侧视推流")
            tap(root, "返回")
            assertEquals("", prefs.stringValue(BlindPreviewSettings.PREF_KEY,""))
            tap(root, "视频来源与画质  ›")
            tap(root, "原车环影读取")
            tap(root, "保存设置（预览）")
            val saved = prefs.stringValue(BlindPreviewSettings.PREF_KEY,"")
            assertEquals(BlindPreviewSettings.Source.RING, BlindPreviewSettings.decode(saved).source)
            // Verify the persisted preference reaches disk before recreating the real activity.
            until("saved preference written on disk") {
                runCatching { File(context.applicationInfo.dataDir, "shared_prefs/cardesk.xml").readText()
                    .contains(saved) }.getOrDefault(false)
            }
            close(first.first); activity = null
            val second = launch(); activity = second.first
            val reopened = second.second
            tap(reopened, "盲区补盲")
            assertEquals(saved, Prefs(context).stringValue(BlindPreviewSettings.PREF_KEY,""))
            assertRuntimeDisabled(reopened)
            val texture = startPreview(reopened)
            assertCompleted(reopened,texture,true)
            tap(reopened,"返回")
            assertFalse(main { texture.isAttachedToWindow })
            // Cancel a real attached second demonstration, not just an unattached mock.
            val cancelled = startPreview(reopened)
            until("second demonstration visibly playing") { main {
                find(reopened,"正在播放合成色条 · 非实时") != null
            } }
            tap(reopened,"返回")
            assertFalse(main { cancelled.isAttachedToWindow })
            until("cancelled native worker fully stopped",12_000) {
                Thread.getAllStackTraces().keys.none { it.name == "blind-demo-preview" && it.isAlive }
            }
            // A new real playback completing proves the process gate did not stay busy/unconfirmed.
            val fresh = startPreview(reopened)
            assertCompleted(reopened,fresh,false)
            tap(reopened,"返回")
            assertFalse(main { fresh.isAttachedToWindow })
            assertRuntimeDisabled(reopened)
            tap(reopened,"本机能力与诊断")
            assertNull(LocalCapabilities.owner.current())
            assertFalse(main { requireNotNull(find(reopened,"复制脱敏信息")).isEnabled })
            close(second.first); activity = null
        } finally {
            activity?.let(::close)
            prefs.setStringValue(BlindPreviewSettings.PREF_KEY,"")
        }
    }
}
