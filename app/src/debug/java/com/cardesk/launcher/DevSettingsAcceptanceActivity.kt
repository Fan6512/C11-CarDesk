package com.cardesk.launcher

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.ui.SettingsOverlay

/**
 * Private, debug-only real-window host for isolated API 28 x86_64 AVD instrumentation.
 * It deliberately does not construct MainActivity/LauncherView or request any permissions.
 * Even an internal launch outside the distinct development package/emulator is rejected.
 */
class DevSettingsAcceptanceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageName != "com.cardesk.launcher.devvalidation" ||
            Build.VERSION.SDK_INT != 28 || "x86_64" !in Build.SUPPORTED_ABIS ||
            Build.HARDWARE !in setOf("ranchu", "goldfish") || Process.myUid() == 1000) {
            finish()
            return
        }
        val settings = SettingsOverlay(this, Prefs(this), Palettes.night)
        settings.onClose = { finish() }
        setContentView(settings)
    }
}
