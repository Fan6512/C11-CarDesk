package com.cardesk.launcher.core.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 无障碍的三个用途（P4）：
 *
 * 1. **界面点歌** —— 目标 App 没有点歌接口时，替用户「点一遍」：
 *    找搜索框 → 输入歌名 → 点结果；
 * 2. **拦截** —— 说完话后的 N 秒里，如果原车音乐 / 地图被拉起来，
 *    连按两次返回把它退回去（没有 root，只能这么干）；
 * 3. **状态自检** —— 设置页那行「无障碍」是开是关。
 *
 * ## 为什么用「轮询扫界面」而不是「事件驱动」
 *
 * 车机 App 的界面结构不统一（有的用 `EditText`、有的自绘搜索框），
 * 事件驱动的状态机会被各种 `TYPE_WINDOW_CONTENT_CHANGED` 打乱。
 * 轮询扫树（700ms 一次，最多 30 秒）实现最短、失败也能自己停。
 */
object LeapA11y {

    /** 我们的服务组件（判断「有没有开」用）。 */
    fun component(context: Context): ComponentName =
        ComponentName(context.packageName, LeapA11yService::class.java.name)

    /** 无障碍服务是否已启用。 */
    fun enabled(context: Context): Boolean = enabledReadOnlyStatus(context) == true

    /** Preserve unknown on an unavailable/failed read instead of treating it as a denial. */
    fun enabledReadOnlyStatus(context: Context): Boolean? {
        val raw = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return null
        if (raw.isEmpty()) return false
        val target = component(context).flattenToString()
        val targetShort = component(context).flattenToShortString()
        return raw.split(':').any { it.equals(target, true) || it.equals(targetShort, true) }
            || service != null
    }

    /** 跳到系统「无障碍」设置页。 */
    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { Logx.w(LogTags.KEYS, "无障碍：打不开设置页", it) }
    }

    @Volatile
    internal var service: LeapA11yService? = null

    private val main = Handler(Looper.getMainLooper())

    /** 说完话后的拦截截止时刻（0 = 不在窗口内）。 */
    @Volatile
    private var shieldUntil = 0L

    /** 界面上次被拦的包（诊断）。 */
    @Volatile
    var lastShieldPkg: String = ""
        private set

    @Volatile
    var lastShieldAt: Long = 0L
        private set

    /** 最近一次窗口切换的前台包名（第328轮：仪表遮罩按指定应用显示用）。 */
    @Volatile
    var lastTopPkg: String = ""

    internal fun attach(s: LeapA11yService) {
        service = s
        Logx.i(LogTags.KEYS, "无障碍：服务已连接")
    }

    /**
     * 设置页改完悬浮球 / 侧边手势开关后调这个。
     *
     * 服务没连上时返回 false —— 调用方据此提示「先去开无障碍」，
     * 而不是让用户对着一个沉默的开关猜。
     */
    fun refreshOverlays(): Boolean {
        val s = service ?: return false
        runCatching { com.cardesk.launcher.core.overlay.OverlayGestures.apply(s) }
            .onFailure { Logx.w(LogTags.KEYS, "无障碍：浮层重建失败", it) }
        return true
    }

    internal fun detach(s: LeapA11yService) {
        if (service === s) {
            service = null
            job = null
            main.removeCallbacks(tick)
            shieldUntil = 0L
        }
        Logx.i(LogTags.KEYS, "无障碍：服务已断开")
    }

    // Both the active window and the action target must still belong to the
    // selected application. An accessibility event may describe a previous window.
    internal fun matchesTarget(expected: String, active: CharSequence?, target: CharSequence?): Boolean =
        expected.isNotBlank() && expected == active?.toString() && expected == target?.toString()

    private fun canGoBack(s: LeapA11yService, pkg: String, prefs: Prefs): Boolean {
        if (service !== s || !inWindow() || !prefs.leapVoiceOn || !prefs.leapShieldOn ||
            pkg == s.packageName) return false
        val selected = prefs.leapShieldMusic.split(',', '，').any {
            val item = it.trim()
            // Legacy default used "kugou" instead of a package name.
            item == pkg || (item == "kugou" && "kugou" in pkg.split('.'))
        }
        return selected && matchesTarget(pkg, runCatching { s.rootInActiveWindow?.packageName }.getOrNull(), pkg)
    }

    /** 打开一个拦截窗口（说完话后调用）。 */
    fun openWindow(context: Context, seconds: Int) {
        shieldUntil = System.currentTimeMillis() + seconds * 1000L
        Logx.i(LogTags.KEYS, "无障碍：拦截窗口开启", "sec" to seconds)
    }

    /** 当前是否在拦截窗口内。 */
    fun inWindow(): Boolean = System.currentTimeMillis() < shieldUntil

    /**
     * 事件回调（由服务转发）。
     *
     * 只在拦截窗口内、且前台包命中黑名单时才动手：连按两次返回。
     */
    internal fun onEvent(s: LeapA11yService, pkg: String?, className: String?) {
        if (pkg == null) return
        if (!inWindow()) return
        val ctx = s.applicationContext
        val prefs = Prefs(ctx)
        if (!canGoBack(s, pkg, prefs)) return
        val now = System.currentTimeMillis()
        // 同一个包 2 秒内只处理一次（车机会连发一串窗口事件）
        if (pkg == lastShieldPkg && now - lastShieldAt < 2_000L) return
        lastShieldPkg = pkg
        lastShieldAt = now
        Logx.i(LogTags.KEYS, "无障碍：拦截原车应用", "pkg" to pkg, "class" to className)
        // 两次返回：有的音乐 App 有二级页（列表 → 详情），一次退不干净
        s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        main.postDelayed({
            if (canGoBack(s, pkg, prefs)) {
                runCatching { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            }
        }, 380)
    }

    // ------------------------------------------------------------------ 界面点歌

    /** 一次待执行的界面点歌。 */
    private data class SearchJob(
        val pkg: String,
        val keyword: String,
        val deadline: Long,
        var enteredTarget: Boolean = false,
        var typed: Boolean = false,
        var clicked: Boolean = false,
    )

    @Volatile
    private var job: SearchJob? = null

    /**
     * 界面点歌：先把目标 App 拉到前台，剩下交给轮询扫树。
     *
     * @return false = 无障碍没开（调用方据此提示用户）
     */
    fun searchByUi(context: Context, pkg: String, keyword: String): Boolean {
        val s = service ?: return false
        if (pkg.isEmpty() || keyword.isEmpty()) return false
        // 拉前台
        runCatching {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            }
        }
        job = SearchJob(pkg, keyword, System.currentTimeMillis() + 30_000L)
        Logx.i(LogTags.KEYS, "无障碍：开始界面点歌", "pkg" to pkg, "kw" to keyword)
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1_200)
        return true
    }

    /** 扫树轮询。 */
    private val tick = object : Runnable {
        override fun run() {
            val s = service
            val current = job
            if (s == null || current == null) return
            if (System.currentTimeMillis() > current.deadline) {
                job = null
                Logx.w(LogTags.KEYS, "无障碍：界面点歌超时", "pkg" to current.pkg)
                return
            }
            val root = runCatching { s.rootInActiveWindow }.getOrNull()
            if (root == null || root.packageName?.toString() != current.pkg) {
                // Allow the initial app launch, but never resume a stale search
                // after the driver has switched to a different application.
                if (current.enteredTarget && root != null) {
                    if (job === current) job = null
                } else main.postDelayed(this, 700)
                return
            }
            current.enteredTarget = true
            fun validTarget(node: AccessibilityNodeInfo): Boolean {
                val active = runCatching { s.rootInActiveWindow }.getOrNull() ?: return false
                return job === current && service === s && node.windowId == active.windowId &&
                    matchesTarget(current.pkg, active.packageName, node.packageName)
            }
            if (!current.typed) {
                val input = findEditable(root, depth = 0)
                if (input != null && !input.isPassword && validTarget(input)) {
                    val ok = fillText(input, current.keyword)
                    current.typed = ok
                    Logx.i(LogTags.KEYS, "无障碍：搜索框已填", "kw" to current.keyword, "ok" to ok)
                }
            } else {
                val row = findClickableByText(root, current.keyword, depth = 0)
                if (row != null && validTarget(row)) {
                    val ok = runCatching {
                        row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }.getOrDefault(false)
                    if (ok) {
                        current.clicked = true
                        job = null
                        Logx.i(LogTags.KEYS, "无障碍：已点结果", "kw" to current.keyword)
                        return
                    }
                }
            }
            main.postDelayed(this, 700)
        }
    }

    /** 找可输入的节点（`EditText` 或带 `ACTION_SET_TEXT` 的）。 */
    private fun findEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 28) return null
        val editable = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } ||
            node.className?.toString()?.contains("EditText") == true
        if (editable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val found = findEditable(child, depth + 1)
            if (found != null) return found
        }
        return null
    }

    /** 写入文字。 */
    private fun fillText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
            .getOrDefault(false)
        if (ok) return true
        // 退路：聚焦 + 粘贴
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        return false
    }

    /** 找「文字里含关键词」且能点的节点（没有可点的就返回自己）。 */
    private fun findClickableByText(
        node: AccessibilityNodeInfo?,
        keyword: String,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 28) return null
        val label = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        val hit = (!TextUtils.isEmpty(label) && label.contains(keyword)) ||
            (!TextUtils.isEmpty(desc) && desc.contains(keyword))
        if (hit && node.isVisibleToUser) {
            var cur: AccessibilityNodeInfo? = node
            var guard = 0
            while (guard < 6) {
                val at: AccessibilityNodeInfo = cur ?: break
                if (at.isClickable) return at
                cur = runCatching { at.parent }.getOrNull()
                guard++
            }
            return node
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val found = findClickableByText(child, keyword, depth + 1)
            if (found != null) return found
        }
        return null
    }

    /** 服务能力配置（由服务自己设）。 */
    internal fun configOf(): AccessibilityServiceInfo = AccessibilityServiceInfo().apply {
        // 第318轮：只收窗口切换事件。
        //
        // 原来同时收 TYPE_WINDOW_CONTENT_CHANGED + INCLUDE_NOT_IMPORTANT_VIEWS +
        // RETRIEVE_INTERACTIVE_WINDOWS，等于全系统每个界面内容变化都回调到我们这里；
        // 车机上还同时装着盲区辅助（com.paoda.blindcam）自己的无障碍服务，两边一起被
        // 高频事件拖着跑，盲区辅助越来越卡。我们只在「说完话后的拦截窗口」里需要知道
        // 前台换了哪个包，WINDOW_STATE_CHANGED 足够；界面点歌走轮询 rootInActiveWindow。
        eventTypes = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        notificationTimeout = 180
    }

    /** 诊断一行。 */
    fun statusText(context: Context): String {
        val on = enabled(context)
        if (!on) return "未开启"
        return "已开启" + if (inWindow()) " · 拦截窗口内" else ""
    }

    /** 让用户直接去「应用详情」里手动开权限的备用入口。 */
    fun openAppDetail(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
