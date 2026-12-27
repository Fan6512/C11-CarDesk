package com.cardesk.launcher.ui.map

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/** No permission acquisition and no alternative control channel. Absence of evidence means unavailable. */
internal class MapEmbedAccess private constructor(val pkg: String, val intent: Intent, val displayFlags: Int, private val uid: Int, private val installedAt: Long) {
    fun stillPermitted(c: Context): Boolean = runCatching {
        val installed = c.packageManager.getPackageInfo(pkg, 0)
        installed.applicationInfo.uid == uid && installed.lastUpdateTime == installedAt &&
            MapRoutePolicy.mayOffer(Build.VERSION.SDK_INT, MapWindowEvidence.canVerifyHost(),
                c.checkSelfPermission("android.permission.ACTIVITY_EMBEDDING") == PackageManager.PERMISSION_GRANTED,
                c.checkSelfPermission("android.permission.INJECT_EVENTS") == PackageManager.PERMISSION_GRANTED)
    }.getOrDefault(false)

    fun allowsLaunch(c: Context, display: Display): Boolean = runCatching {
        display.isValid && display.displayId > 0 && display.flags and Display.FLAG_PRIVATE != 0 &&
            stillPermitted(c) && if (Build.VERSION.SDK_INT >= 29) {
                c.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(c, display.displayId, intent)
            } else {
                // No public preflight before Q. Do not launch merely on the basis of permissions.
                false
            }
    }.getOrDefault(false)

    companion object {
        fun hint(c: Context, pkg: String): String = when {
            candidate(c, pkg) != null -> "可以尝试系统内嵌，点此选择（仅限中控卡片）"
            Build.VERSION.SDK_INT < 30 -> "此系统无法核实独立屏上的触摸目标。点此选择悬浮或正常打开"
            else -> "尚未确认系统授权及地图的内嵌支持。点此选择悬浮或正常打开"
        }

        fun candidate(c: Context, pkg: String): MapEmbedAccess? = runCatching {
            if (pkg.isBlank() || pkg == c.packageName || !MapRoutePolicy.mayOffer(Build.VERSION.SDK_INT,
                    MapWindowEvidence.canVerifyHost(),
                    c.checkSelfPermission("android.permission.ACTIVITY_EMBEDDING") == PackageManager.PERMISSION_GRANTED,
                    c.checkSelfPermission("android.permission.INJECT_EVENTS") == PackageManager.PERMISSION_GRANTED)) return null
            // AOSP P exposed this display-scoped forwarder; stock Q/R do not. No fallback to injection.
            // A qualified OEM compatibility build must actually expose it even to offer the experiment.
            Class.forName("android.hardware.input.InputManager").getMethod("createInputForwarder", Int::class.javaPrimitiveType)
            val pm = c.packageManager
            if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) return null
            val launch = pm.getLaunchIntentForPackage(pkg)?.component ?: return null
            if (launch.packageName != pkg) return null
            val a = pm.getActivityInfo(launch, 0)
            // Only the declared, normal launcher activity, never a singleTask/shared instrument task or alias.
            if (!a.enabled || !a.exported || a.targetActivity != null || a.launchMode != ActivityInfo.LAUNCH_MULTIPLE ||
                a.flags and ActivityInfo.FLAG_ALLOW_TASK_REPARENTING != 0) return null
            // These are documented platform contract fields in AOSP, not public on every SDK/ROM.
            // Never override visibility, substitute guessed bit masks, or request hidden API exemptions.
            val optIn = ActivityInfo::class.java.getField("FLAG_ALLOW_EMBEDDED").getInt(null)
            if (a.flags and optIn == 0) return null
            val resizable = ActivityInfo::class.java.getField("RESIZE_MODE_RESIZEABLE").getInt(null)
            if (ActivityInfo::class.java.getField("resizeMode").getInt(a) != resizable) return null
            val destroy = DisplayManager::class.java.getField("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL").getInt(null)
            if (destroy == 0) return null
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(launch)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            MapEmbedAccess(pkg, intent, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or destroy,
                a.applicationInfo.uid, pm.getPackageInfo(pkg, 0).lastUpdateTime)
        }.getOrNull()
    }
}
