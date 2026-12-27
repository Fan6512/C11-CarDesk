package com.cardesk.launcher.ui.map

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.cardesk.launcher.vehicle.leap.OemPanelGuard
import com.cardesk.launcher.ui.pip.PipMirrorHost

/** One center card. Its lifetime never owns the map process or the instrument display. */
class NavMapSlot(context: Context) : FrameLayout(context) {
    enum class Mode { FLOAT, EMBED }
    var onStatus: ((String) -> Unit)? = null
    var blockedCheck: (() -> Boolean)? = null
    var yieldReasonProvider: (() -> String)? = null
    var wallpaperSlice: ((Rect) -> android.graphics.Bitmap?)? = null
    var onChooseFloat: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val coldHome = Handler(Looper.getMainLooper())
    private val owner = MapSlotEpoch()
    private val windows = WindowSampler(context.applicationContext) { if (active()) tickBlockedNow() }
    private fun centerWindows() = windows.read(display?.displayId ?: -1)
    private fun positiveCenter() = MapWindowEvidence.centerClear(centerWindows(), context.packageName, pkg, rect())
    private var chooser: android.app.AlertDialog? = null
    private fun showChoice(builder: android.app.AlertDialog.Builder) {
        if (chooser != null) return
        val dialog = builder.create()
        chooser = dialog
        dialog.setOnDismissListener { if (chooser === dialog) chooser = null }
        dialog.show()
    }
    private val mask = FloatCornerMaskWindow(context)
    private var mode = Mode.FLOAT
    private var pkg = ""
    private var visible = false
    private var suspended = false
    private var resizing = false
    private var blocked = false
    private var sent: Rect? = null
    private data class Handoff(val pkg: String, val screen: Int, val bounds: Rect)
    private var handoff: Handoff? = null
    private var handoffCheckAt = -1_000L
    private var maskTried: Rect? = null
    private var maskRect: Rect? = null
    private var warmed = false
    private var failedShow = false
    private var embedCurtain: View? = null
    private var checkedAt = 0L
    private var embed: PipMirrorHost? = null
    private var closePending: String? = null
    private val status = TextView(context).apply {
        setTextColor(-1); textSize = 17f; gravity = Gravity.CENTER
        setBackgroundColor(0x66000000); setPadding(12, 6, 12, 6)
    }
    init {
        addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setOnClickListener { tap() }
    }

    private fun say(s: String) {
        if (status.text != s) { status.text = s; onStatus?.invoke(s) }
        status.visibility = View.VISIBLE
    }
    private fun active() = visible && !suspended && isAttachedToWindow && pkg.isNotBlank()
    private fun blockedNow() = runCatching { OemPanelGuard.shouldYield() || blockedCheck?.invoke() == true }.getOrDefault(true)
    private fun usable() = active() && hasWindowFocus() && !resizing && !blockedNow() && !blocked && positiveCenter()
    private fun later(delay: Long, action: () -> Unit) {
        val t = owner.current
        main.postDelayed({ if (owner.current === t) action() }, delay)
    }
    private fun cancelScope() {
        owner.renew(); main.removeCallbacksAndMessages(null); coldHome.removeCallbacksAndMessages(null)
        chooser?.dismiss(); chooser = null
    }
    private fun hideMask() { mask.hide(); maskRect = null }
    private fun canHandoff(): Boolean {
        val pending = handoff ?: return true
        val now = SystemClock.elapsedRealtime()
        if (now - handoffCheckAt >= 1000) {
            handoffCheckAt = now
            val ws = if (display?.displayId == pending.screen) centerWindows() else null
            // Non-empty complete evidence: a null/unidentified overlapping window is not absence.
            if (!ws.isNullOrEmpty() && ws.none { Rect.intersects(it.rect, pending.bounds) &&
                (it.pkg == null || it.pkg == pending.pkg) }) {
                handoff = null
                return true
            }
        }
        say("已请求收起上一地图；若已收起，点此确认切换")
        return false
    }
    private fun hideCenter() {
        embed?.release(); embed?.let { removeView(it.view) }; embed = null
        embedCurtain?.let { removeView(it) }; embedCurtain = null
        failedShow = false; isClickable = true
        hideMask()
        if (sent != null) closePending = pkg
        retryClose()
        sent = null
    }
    private fun retryClose(): Boolean {
        val old = closePending ?: return true
        if (!FloatMap.close(context, old)) return false
        closePending = null
        return true
    }
    fun configure(mode: Mode, pkg: String, pageVisible: Boolean) {
        val changed = this.mode != mode || this.pkg != pkg
        if (changed) {
            windows.reset()
            if (sent != null && this.pkg.isNotEmpty()) {
                handoff = display?.displayId?.let { Handoff(this.pkg, it, Rect(sent!!)) }
                handoffCheckAt = -1_000L
            }
            windows.reset(); cancelScope(); hideCenter(); warmed = false; checkedAt = 0L
            this.mode = mode; this.pkg = pkg; visible = pageVisible; suspended = false; blocked = false
            restart()
        } else setPageVisible(pageVisible)
    }
    fun setPageVisible(value: Boolean, hostStopped: Boolean = false) {
        if (suspended || (visible == value && (value || !owner.hasHome() || hostStopped))) return
        visible = value; windows.reset()
        // Only onStop from a successful, explicitly initiated wake may keep its one-shot Home ticket.
        // A page change, reconfiguration, takeover, release or ordinary backgrounding still invalidates it.
        if (!value && hostStopped && owner.hasHome()) main.removeCallbacksAndMessages(null) else cancelScope()
        hideCenter(); blocked = false
        if (value) restart()
    }
    fun setResizing(value: Boolean) {
        if (resizing == value) return
        resizing = value
        if (value) { hideMask(); embed?.beginDragPreview() } else {
            embed?.endDragPreview()
            if (mode == Mode.FLOAT && usable()) later(120) { place() }
        }
    }
    fun release() {
        windows.reset(); cancelScope(); hideCenter(); visible = false; suspended = true; warmed = false; blocked = false; pkg = ""
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (active()) restart() }
    override fun onDetachedFromWindow() {
        windows.reset(); cancelScope(); hideCenter(); warmed = false; checkedAt = 0L
        super.onDetachedFromWindow()
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed && mode == Mode.FLOAT && usable()) later(160) { place() }
    }
    private fun restart() {
        if (!active()) { if (visible && pkg.isEmpty()) say("请先选择地图应用"); return }
        main.removeCallbacksAndMessages(null)
        if (mode == Mode.EMBED) describeEmbed() else say("正在连接悬浮地图…")
        later(0) { tick() }
    }
    fun tickBlockedNow() {
        if (!active()) return
        // Never mask a real OEM/desktop takeover. Only an explicitly armed cold start may lose ordinary focus.
        val next = mustYield()
        if (next == blocked) return
        blocked = next
        cancelScope()
        if (blocked) { windows.reset(); hideCenter(); say("原车窗口未确认或遮挡中，暂不贴窗。可从应用列表正常打开地图或在设置中切换模式") }
        else if (mode == Mode.EMBED) describeEmbed()
        later(0) { tick() }
    }
    private fun mustYield(): Boolean {
        val ws = centerWindows() // keep the 800 ms key observer alive even while a previous edge holds.
        if (blockedNow()) return true
        if (ws?.any { it.pkg?.contains("carcontrol", ignoreCase = true) == true } == true) return true
        // The narrow cold-start exception only keeps the ticket; it cannot place or report visibility.
        if (owner.hasHome()) return false
        return (chooser == null && !hasWindowFocus()) ||
            !MapWindowEvidence.centerClear(ws, context.packageName, pkg, rect())
    }

    private fun tick() {
        if (!active()) return
        if (mustYield() != blocked) { tickBlockedNow(); return }
        if (usable()) {
            if (closePending != null) { say("上一地图的收起请求发送失败，点此重试") }
            else if (mode == Mode.FLOAT) {
                place()
                if (sent != null && SystemClock.elapsedRealtime() - checkedAt >= 1000) refreshMask()
            } else {
                val h = embed
                if (h != null && h.mapReady && !MapWindowEvidence.soleTarget(h.displayId ?: -1, pkg)) h.onMapState?.invoke(false)
            }
        }
        later(250) { tick() }
    }
    private fun rect(): Rect {
        val bounds = Rect()
        if (!getGlobalVisibleRect(bounds)) return Rect()
        val origin = IntArray(2); rootView.getLocationOnScreen(origin)
        bounds.offset(origin[0], origin[1])
        return bounds
    }
    private var tried: Rect? = null
    private var triedOwner: MapSlotEpoch.Ticket? = null
    private fun place(retry: Boolean = false) {
        if (!usable() || mode != Mode.FLOAT || closePending != null || !canHandoff()) return
        val bounds = rect()
        if (bounds.width() < 80 || bounds.height() < 80) return
        if (!retry && triedOwner === owner.current && tried == bounds) return
        triedOwner = owner.current; tried = Rect(bounds)
        if (!FloatMap.supports(context, pkg)) { say("此地图未声明兼容悬浮协议，点此正常打开"); return }
        if (!FloatMap.place(context, pkg, bounds, com.cardesk.launcher.core.Shape.CARD.toFloat())) {
            failedShow = true; hideMask(); say("悬浮请求发送失败，点此重试"); return
        }
        failedShow = false; sent = Rect(bounds); hideMask(); maskTried = null; checkedAt = SystemClock.elapsedRealtime()
        say("悬浮请求已发送，等待地图显示；点此打开地图")
        if (!warmed) {
            val t = owner.beginProbe() ?: return
            val target = pkg
            val app = context.applicationContext
            Thread({
                val alive = runCatching { FloatMap.probeAlive(app, target) }.getOrDefault(false)
                main.post {
                    if (!owner.finishProbe(t) || !usable() || mode != Mode.FLOAT) return@post
                    warmed = true
                    // Failure to bind is not proof of a dead process. Never steal foreground on a timeout.
                    if (alive) later(600) { place(retry = true) }
                }
            }, "cardesk-map-probe").start()
        }
    }
    fun refreshMask() {
        checkedAt = SystemClock.elapsedRealtime()
        val r = sent
        val id = display?.displayId
        if (mode != Mode.FLOAT || !usable() || r == null || id == null || r != rect() ||
            !MapWindowEvidence.visibleCard(centerWindows(), pkg, r)) {
            if (maskRect != null) hideMask()
            if (r != null && mode == Mode.FLOAT && usable()) say("悬浮请求已发送，显示待确认")
            return
        }
        say("已确认地图窗口位于卡片")
        if (maskTried != r) {
            val slice = wallpaperSlice?.invoke(r) ?: return
            maskTried = Rect(r)
            mask.show(r, slice, com.cardesk.launcher.core.Shape.CARD.toFloat(), false)
            if (mask.isShowing) maskRect = Rect(r) else if (!slice.isRecycled) slice.recycle()
        }
    }
    private fun tap() {
        if (!usable()) return
        if (!retryClose()) { say("收起请求仍未能发送，请在上一地图内收起悬浮窗"); return }
        if (!canHandoff()) {
            val t = owner.current
            showChoice(android.app.AlertDialog.Builder(context).setMessage("请先确认旧地图的悬浮窗已从中控收起。")
                .setNegativeButton("取消", null).setPositiveButton("已经收起") { _, _ ->
                    if (owner.current === t && active() && !blockedNow()) {
                        handoff = null
                        if (mode == Mode.EMBED) describeEmbed() else later(120) { place(retry = true) }
                    }
                })
            return
        }
        if (mode == Mode.EMBED && embed != null) return
        if (mode == Mode.EMBED) { chooseEmbed(); return }
        if ((failedShow || sent == null) && FloatMap.supports(context, pkg)) { place(retry = true); return }
        val screen = display?.displayId ?: return
        val protocol = FloatMap.supports(context, pkg)
        if (!FloatMap.wake(context, pkg)) { say("地图没有可打开的入口"); return }
        if (!protocol) return
        warmed = true
        val target = pkg
        val t = owner.armHome()
        val deadline = SystemClock.elapsedRealtime() + 3_500
        coldHome.removeCallbacksAndMessages(null)
        coldHome.postDelayed({
            WindowSampler.once(screen, context.applicationContext) { ws, key ->
                if (!owner.takeHome(t) || suspended || mode != Mode.FLOAT || display?.displayId != screen) return@once
                key?.let(OemPanelGuard::acceptKey)
                if (blockedNow()) return@once
                val awake = context.getSystemService(PowerManager::class.java)?.isInteractive == true
                val unlocked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
                if (MapRoutePolicy.mayReturn(SystemClock.elapsedRealtime(), deadline, awake, unlocked,
                        MapWindowEvidence.foreground(ws, target))) FloatMap.goHome(context, screen)
            }
        }, 2_200)
    }

    private fun describeEmbed() { say(MapEmbedAccess.hint(context, pkg)) }
    private fun chooseEmbed() {
        val t = owner.current; val target = pkg
        val can = MapEmbedAccess.candidate(context, target)
        val labels = if (can != null) arrayOf("尝试系统内嵌", "正常打开地图", "切换到悬浮") else arrayOf("正常打开地图", "切换到悬浮")
        showChoice(android.app.AlertDialog.Builder(context).setTitle("中控地图").setItems(labels) { _, index ->
            if (owner.current !== t || !active() || resizing || blockedNow() || !positiveCenter() || mode != Mode.EMBED || pkg != target) return@setItems
            when (labels[index]) {
                "正常打开地图" -> if (!FloatMap.wake(context, target)) say("未找到地图入口")
                "切换到悬浮" -> onChooseFloat?.invoke()
                else -> startEmbed()
            }
        })
    }
    private fun startEmbed() {
        if (embed != null || !active() || resizing || blockedNow() || !canHandoff()) return
        val access = MapEmbedAccess.candidate(context, pkg) ?: run { describeEmbed(); return }
        val t = owner.current
        val host = PipMirrorHost(context, access)
        embed = host; isClickable = false
        host.onMapState = { ready ->
            if (owner.current === t && embed === host) {
                if (ready) { embedCurtain?.visibility = View.GONE; status.visibility = View.GONE } else {
                    host.release(); removeView(host.view); embed = null; isClickable = true
                    embedCurtain?.let { removeView(it) }; embedCurtain = null
                    say("未确认受许可的地图画面和输入通道。点此选择悬浮或正常打开")
                }
            }
        }
        addView(host.view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        embedCurtain = View(context).apply { setBackgroundColor(0xff202020.toInt()) }.also {
            addView(it, 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        say("正在核实内嵌地图窗口…")
        host.start(pkg, access.intent) { }
        later(3_000) { if (embed === host && !host.mapReady) host.onMapState?.invoke(false) }
    }
}
