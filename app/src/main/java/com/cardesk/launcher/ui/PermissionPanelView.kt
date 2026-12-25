package com.cardesk.launcher.ui

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.perm.AutoAdbPermissioner
import com.cardesk.launcher.core.perm.PermCatalog
import com.cardesk.launcher.core.perm.PermId
import com.cardesk.launcher.core.perm.PermItemStatus
import com.cardesk.launcher.core.perm.PermTier
import com.cardesk.launcher.core.perm.PermissionCenter
import com.cardesk.launcher.core.perm.RuntimeBatch
import com.cardesk.launcher.core.perm.WifiAdbEnabler
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.widget.OverlayBackdrop
import java.util.ArrayDeque

/**
 * 权限自查与一键授权面板（风格对齐 [NavSlotDialog]：全屏遮罩 + Palette/Skin 圆角面板，1920×1080 设计坐标）。
 *
 * 交互规则：
 * - **自动开通模式**（启动缺必需/推荐权限自动弹出时）：面板打开即后台跑 [AutoAdbPermissioner]：
 *   已有 ADB/底座直接 shell 批量授 → 静默 ADB 连接 → 未开 5555 时调用内嵌已授权原生组件开无线 ADB →
 *   未信任公钥时按「每次开机/会话最多一次」弹一次「允许 USB 调试」→ 连上后直连 ADB 批量授并回读。
 *   自动模式下**不**自动连环弹运行时框或跳设置页；全部就绪后自动收起面板，不影响驾驶。
 * - **「一键授权全部缺失」**：走同一开通流程（手动模式允许重试与再次请求公钥授权）；剩余可用系统弹窗申请的
 *   运行时权限（定位 → 存储 → 录音）**严格串行**弹出；仍剩的特殊设置项明确提示逐行处理。
 * - **单项「去授权」**：对该项先走静默/ADB 流程，未成功则立刻走该项的系统弹窗或系统设置页。
 * - 从系统设置页返回桌面（`MainActivity.onResume`）会回调 [onHostResume] **自动复检刷新**，无需手动点重查。
 * - 关闭面板**不会**中断已在后台执行的授权，跑完会刷新 `PermissionCenter.lastSnapshot`（面板已关则 Toast 汇报）。
 */
class PermissionPanelView(
    context: Context,
    private val pal: Palette,
    private val activity: Activity,
    initial: List<PermItemStatus>?,
    private val autoStartProvision: Boolean = false,
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var closed = false

    private var statuses: List<PermItemStatus> = initial ?: emptyList()
    private var checking = false
    private var granting = false
    private var autoProvisionAttempted = false
    private var notifiedAllReady = false

    /** 后台采样、主线程只读的通道缓存（避免在 UI 线程起 getprop 进程或做底座 HTTP 探测）。 */
    private var channelLabelCached = ""
    private var wifiAdbOnCached = false

    /** 串行运行时权限队列，一次只弹一组系统授权框。 */
    private val runtimeQueue = ArrayDeque<RuntimeBatch>()
    private var activeRuntimeCode: Int? = null

    private lateinit var scrim: OverlayBackdrop
    private lateinit var sheet: FrameLayout
    private lateinit var summaryTv: TextView
    private lateinit var channelTv: TextView
    private lateinit var progressTv: TextView
    private lateinit var listCol: LinearLayout
    private lateinit var grantAllBtn: TextView
    private lateinit var grantRequiredBtn: TextView
    private lateinit var autoCheckBtn: TextView

    init {
        build()
        if (initial == null) {
            // refreshStatuses 完成后会自动触发 startAutoProvision（避免与检查线程并发 checkAll）
            refreshStatuses(silent = false)
        } else {
            renderList()
            updateHeader()
            if (autoStartProvision) {
                post { startAutoProvision() }
            }
        }
    }

    private fun build() {
        scrim = OverlayBackdrop(context).apply {
            palette = this@PermissionPanelView.pal
            withScrim = true
            isClickable = true
            setOnClickListener { close() }
        }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        sheet = FrameLayout(context).apply {
            background = Skin.flat(Shape.CARD, fill = pal.surface)
        }
        addView(sheet, LayoutParams(PANEL_W, PANEL_H, Gravity.CENTER))

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 30, 40, 28)
        }
        sheet.addView(rootCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---------------------------------------------------------------- 顶栏
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rootCol.addView(header, LinearLayout.LayoutParams(-1, 80))

        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        titleCol.addView(
            Ui.text(context, "权限自查与授权", 34f, pal.text, bold = true),
            LinearLayout.LayoutParams(-2, -2),
        )
        summaryTv = Ui.text(context, "", 20f, pal.textDim)
        titleCol.addView(
            summaryTv,
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = 10 },
        )

        header.addView(button("重新检查", primary = false, width = 160, height = 58) {
            refreshStatuses(silent = false)
        })
        header.addView(button("完成", primary = false, width = 130, height = 58) {
            close()
        }, LinearLayout.LayoutParams(130, 58).apply { leftMargin = 16 })

        // ---------------------------------------------------------------- 通道说明
        channelTv = Ui.text(context, "", 18f, pal.textDim).apply {
            setLineSpacing(0f, 1.2f)
        }
        rootCol.addView(
            channelTv,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10 },
        )
        progressTv = Ui.text(context, "", 19f, pal.accent, bold = true)
        rootCol.addView(
            progressTv,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 },
        )

        // ---------------------------------------------------------------- 权限列表
        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listCol, LinearLayout.LayoutParams(-1, -2))
        rootCol.addView(
            scroll,
            LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 14; bottomMargin = 16 },
        )

        // ---------------------------------------------------------------- 底部操作栏
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rootCol.addView(footer, LinearLayout.LayoutParams(-1, 62))

        grantAllBtn = button("一键授权全部缺失", primary = true, width = 0, height = 62) {
            grantAll(requiredOnly = false)
        }
        footer.addView(grantAllBtn, LinearLayout.LayoutParams(0, 62, 1f).apply { rightMargin = 12 })

        grantRequiredBtn = button("补必需权限", primary = false, width = 190, height = 62) {
            grantAll(requiredOnly = true)
        }
        footer.addView(grantRequiredBtn, LinearLayout.LayoutParams(190, 62).apply { rightMargin = 12 })

        autoCheckBtn = button("", primary = false, width = 236, height = 62) {
            val now = PermissionCenter.isAutoCheckEnabled(context)
            PermissionCenter.setAutoCheckEnabled(context, !now)
            updateAutoCheckBtn()
            Toast.makeText(
                context,
                if (!now) "已开启启动权限自查提醒" else "已关闭启动自动弹窗（仍可在设置中手动检查）",
                Toast.LENGTH_SHORT,
            ).show()
        }
        footer.addView(autoCheckBtn, LinearLayout.LayoutParams(236, 62).apply { rightMargin = 12 })

        footer.addView(button("稍后再说", primary = false, width = 160, height = 62) {
            close()
        }, LinearLayout.LayoutParams(160, 62))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Motion.enterSheet(sheet, scrim)
    }

    override fun onDetachedFromWindow() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        onClose?.invoke()
    }

    /** 从系统设置页 / 授权弹窗返回桌面时调用：延迟一点等系统状态落盘再重查。 */
    fun onHostResume() {
        if (closed || granting || activeRuntimeCode != null) return
        handler.postDelayed({
            if (!closed && !granting && activeRuntimeCode == null) refreshStatuses(silent = true)
        }, RESUME_RECHECK_DELAY_MS)
    }

    private fun updateAutoCheckBtn() {
        val on = PermissionCenter.isAutoCheckEnabled(context)
        autoCheckBtn.text = "启动自动提醒：" + (if (on) "开" else "关")
    }

    private fun updateHeader() {
        summaryTv.text = PermCatalog.summary(statuses)
        val adbState = if (wifiAdbOnCached) "无线 ADB 开关已开" else "无线 ADB 未开启"
        channelTv.text = when {
            channelLabelCached.isNotEmpty() -> "当前静默授权通道：$channelLabelCached · $adbState（可直接后台授予，无需逐个跳设置）"
            else -> "当前通道：$adbState（缺少权限时将自动开通无线 ADB 并走一次性授权，也可点「去授权」用系统弹窗/设置页）"
        }
        updateAutoCheckBtn()
        val missingRequired = PermCatalog.missingIds(statuses, PermTier.REQUIRED).size
        grantRequiredBtn.alpha = if (missingRequired > 0 && !granting) 1f else 0.45f
        grantAllBtn.text = when {
            granting -> "正在自动开通并授权…"
            missingIdsAll().isEmpty() -> "权限已全部就绪"
            else -> "一键授权全部缺失（${missingIdsAll().size} 项）"
        }
    }

    private fun missingIdsAll(): List<PermId> = PermCatalog.missingIds(statuses)

    private fun renderList() {
        listCol.removeAllViews()
        val ordered = PermCatalog.ALL.mapNotNull { sp -> statuses.firstOrNull { it.id == sp.id } }
        for (st in ordered) {
            listCol.addView(buildRow(st), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })
        }
    }

    private fun buildRow(st: PermItemStatus): View {
        val spec = PermCatalog.spec(st.id)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 18, 24, 18)
            background = Ui.round(pal.surfaceSoft, 18f, 1f, pal.stroke)
        }

        val info = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        row.addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 20 })

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        info.addView(titleRow)
        titleRow.addView(Ui.text(context, spec.title, 25f, pal.text, bold = true))

        val tierColor = when (spec.tier) {
            PermTier.REQUIRED -> pal.warn
            PermTier.RECOMMENDED -> pal.accent
            PermTier.OPTIONAL -> pal.textFaint
        }
        val badge = Ui.text(context, spec.tier.label, 16f, tierColor, bold = true).apply {
            setPadding(12, 5, 12, 5)
            background = Ui.round(pal.surface, Shape.PILL)
        }
        titleRow.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = 14 })

        info.addView(
            Ui.text(context, spec.reason, 18f, pal.textDim),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 },
        )
        info.addView(
            Ui.text(context, st.detail, 18f, if (st.granted) pal.ok else pal.warn).apply {
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 },
        )

        val right = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(right, LinearLayout.LayoutParams(-2, -2))

        val statusPill = Ui.text(
            context,
            if (st.granted) "已授权" else "未授予",
            20f,
            if (st.granted) pal.ok else pal.warn,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(22, 12, 22, 12)
            background = Ui.round(if (st.granted) pal.accentSoft else pal.surface, Shape.PILL)
        }
        right.addView(statusPill, LinearLayout.LayoutParams(-2, 60))

        if (!st.granted) {
            val goBtn = button("去授权", primary = true, width = 150, height = 60) {
                grantSingle(st.id)
            }
            right.addView(goBtn, LinearLayout.LayoutParams(150, 60).apply { leftMargin = 16 })

            val manualBtn = button("系统设置", primary = false, width = 140, height = 60) {
                openManualSettings(st.id)
            }
            right.addView(manualBtn, LinearLayout.LayoutParams(140, 60).apply { leftMargin = 12 })
        }
        return row
    }

    private fun button(
        text: String,
        primary: Boolean,
        width: Int,
        height: Int,
        onClick: () -> Unit,
    ): TextView {
        return Ui.text(
            context,
            text,
            21f,
            if (primary) pal.accentInk else pal.text,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            background = if (primary) {
                Ui.round(pal.accent, 18f)
            } else {
                Ui.round(pal.surfaceSoft, 18f, 1f, pal.stroke)
            }
            pressFeedback()
            layoutParams = LinearLayout.LayoutParams(width, height)
            setOnClickListener { onClick() }
        }
    }

    // ------------------------------------------------------------------ 授权流程

    fun refreshStatuses(silent: Boolean) {
        if (checking || closed || granting) return
        checking = true
        if (!silent) progressTv.text = "正在后台检查权限状态…"
        val fallbackStatuses = statuses
        Thread({
            val app = activity.applicationContext
            val res = runCatching {
                PermissionCenter.checkAll(app, freshProbe = true)
            }.getOrElse { fallbackStatuses }
            val channel = runCatching { PermissionCenter.shellChannelLabel() }.getOrDefault("")
            val adbOn = runCatching { WifiAdbEnabler.wifiAdbEnabled() }.getOrDefault(false)
            handler.post {
                checking = false
                if (closed) return@post
                statuses = res
                channelLabelCached = channel
                wifiAdbOnCached = adbOn
                if (!granting) progressTv.text = ""
                renderList()
                updateHeader()
                if (missingIdsAll().isEmpty() && !notifiedAllReady) {
                    notifiedAllReady = true
                    Toast.makeText(context, "所有权限均已就绪", Toast.LENGTH_SHORT).show()
                }
                if (autoStartProvision && !autoProvisionAttempted && !granting) {
                    startAutoProvision()
                }
            }
        }, "perm-center-check").apply { isDaemon = true }.start()
    }

    /**
     * 启动面板自动触发的自动开通（每次面板实例最多一次）。
     * 只跑静默/ADB 通道与一次 RSA 框，不自动连环弹运行时权限框；全部就绪后自动收起面板。
     */
    fun startAutoProvision() {
        if (closed || autoProvisionAttempted || granting) return
        autoProvisionAttempted = true
        granting = true
        setGrantButtonsEnabled(false)
        progressTv.text = "准备自动补齐缺失权限…"
        updateHeader()
        val snapshotOnMain = statuses
        Thread({
            val app = activity.applicationContext
            val baseSnapshot = if (snapshotOnMain.isNotEmpty()) snapshotOnMain else {
                runCatching { PermissionCenter.checkAll(app, freshProbe = true) }.getOrDefault(emptyList())
            }
            if (baseSnapshot.isEmpty()) {
                handler.post {
                    granting = false
                    if (closed) return@post
                    progressTv.text = "权限检查失败，请点「重新检查」"
                    setGrantButtonsEnabled(true)
                    updateHeader()
                }
                return@Thread
            }
            // 自动模式只补「必需/推荐」项：可选项（如录音频谱）缺失不该阻止面板自动收起。
            val ids = PermCatalog.missingIds(baseSnapshot).filter { PermCatalog.spec(it).tier != PermTier.OPTIONAL }
            if (ids.isEmpty()) {
                val channel = runCatching { PermissionCenter.shellChannelLabel() }.getOrDefault("")
                val adbOn = runCatching { WifiAdbEnabler.wifiAdbEnabled() }.getOrDefault(false)
                handler.post {
                    granting = false
                    if (closed) return@post
                    statuses = baseSnapshot
                    channelLabelCached = channel
                    wifiAdbOnCached = adbOn
                    progressTv.text = "所有权限均已就绪"
                    setGrantButtonsEnabled(true)
                    renderList()
                    updateHeader()
                    scheduleAutoCloseIfReady()
                }
                return@Thread
            }
            val outcome = runCatching {
                AutoAdbPermissioner.provisionBlocking(
                    context = app,
                    ids = ids,
                    manual = false,
                    onProgress = { msg -> handler.post { if (!closed && granting) progressTv.text = msg } },
                    shouldContinue = { !closed },
                )
            }.getOrElse {
                PermissionCenter.ShellGrantOutcome(
                    statuses = baseSnapshot,
                    shellTried = false,
                    message = "自动授权异常：" + (it.message ?: it.javaClass.simpleName),
                )
            }
            val channel = runCatching { PermissionCenter.shellChannelLabel() }.getOrDefault("")
            val adbOn = runCatching { WifiAdbEnabler.wifiAdbEnabled() }.getOrDefault(false)
            // 桌面自己的权限刚打通（shell 通道可能刚就绪）→ 补跑一次乐盯的静默安装 / 代授权
            runCatching {
                com.cardesk.launcher.blind.BlindAssistant.ensureProvisionedAsync(app, "perm-panel-auto")
            }
            val stillMissing = ids.filter { id -> outcome.statuses.any { st -> st.id == id && !st.granted } }
            handler.post {
                granting = false
                statuses = outcome.statuses
                channelLabelCached = channel
                wifiAdbOnCached = adbOn
                if (closed) return@post
                progressTv.text = if (stillMissing.isEmpty()) "所选权限已全部就绪" else outcome.message
                setGrantButtonsEnabled(true)
                renderList()
                updateHeader()
                if (stillMissing.isEmpty()) {
                    scheduleAutoCloseIfReady()
                } else {
                    Logx.i(LogTags.SETTING, "自动开通后仍有权限未授予（交由用户决定）", "missing" to stillMissing.joinToString(","))
                }
            }
        }, "perm-center-auto-provision").apply { isDaemon = true }.start()
    }

    private fun scheduleAutoCloseIfReady() {
        handler.postDelayed({
            if (!closed && !granting && missingIdsAll().isEmpty()) close()
        }, AUTO_CLOSE_ALL_READY_MS)
    }

    private fun grantAll(requiredOnly: Boolean) {
        if (granting || closed || activeRuntimeCode != null || runtimeQueue.isNotEmpty()) return
        val ids = if (requiredOnly) {
            PermCatalog.missingIds(statuses, PermTier.REQUIRED)
        } else {
            missingIdsAll()
        }
        if (ids.isEmpty()) {
            refreshStatuses(silent = true)
            return
        }
        granting = true
        setGrantButtonsEnabled(false)
        progressTv.text = "开始处理 ${ids.size} 项缺失权限…"
        runShellThenFollowUp(ids)
    }

    private fun grantSingle(id: PermId) {
        if (granting || closed || activeRuntimeCode != null || runtimeQueue.isNotEmpty()) return
        granting = true
        setGrantButtonsEnabled(false)
        progressTv.text = "正在为「${PermCatalog.spec(id).title}」申请权限…"
        runShellThenFollowUp(listOf(id), single = true)
    }

    /** 后台走自动 ADB 开通 + shell 批量授权；回主线程刷新，手动点击允许对剩余项接续运行时弹窗/设置页。 */
    private fun runShellThenFollowUp(ids: List<PermId>, single: Boolean = false) {
        val snapshotOnMain = statuses
        Thread({
            val app = activity.applicationContext
            val outcome = runCatching {
                AutoAdbPermissioner.provisionBlocking(
                    context = app,
                    ids = ids,
                    manual = true,
                    onProgress = { msg -> handler.post { if (!closed) progressTv.text = msg } },
                )
            }.getOrElse {
                PermissionCenter.ShellGrantOutcome(
                    statuses = snapshotOnMain,
                    shellTried = false,
                    message = "授权执行异常：" + (it.message ?: it.javaClass.simpleName),
                )
            }
            val channel = runCatching { PermissionCenter.shellChannelLabel() }.getOrDefault("")
            val adbOn = runCatching { WifiAdbEnabler.wifiAdbEnabled() }.getOrDefault(false)
            // 手动一键授权完成后同样补跑乐盯准备（通道已通时直接静默装好）
            runCatching {
                com.cardesk.launcher.blind.BlindAssistant.ensureProvisionedAsync(app, "perm-panel-manual")
            }
            handler.post {
                statuses = outcome.statuses
                channelLabelCached = channel
                wifiAdbOnCached = adbOn
                granting = false
                if (closed) {
                    Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                    return@post
                }
                progressTv.text = outcome.message
                setGrantButtonsEnabled(true)
                renderList()
                updateHeader()
                Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()

                val stillMissing = ids.filter { id -> statuses.any { st -> st.id == id && !st.granted } }
                if (stillMissing.isEmpty()) {
                    progressTv.text = "所选权限均已就绪"
                    scheduleAutoCloseIfReady()
                    return@post
                }
                val batches = PermCatalog.runtimeBatches(stillMissing)
                if (batches.isNotEmpty()) {
                    startRuntimeBatches(batches)
                } else if (single) {
                    // 单项授权且不支持运行时弹窗：直接帮用户跳到对应系统设置页
                    openManualSettings(stillMissing.first(), quiet = true)
                } else {
                    val titles = stillMissing.map { PermCatalog.spec(it).title }.joinToString("、")
                    progressTv.text = "仍需手动开启：$titles（点对应行的「去授权」可直接跳转设置页）"
                }
            }
        }, "perm-center-grant").apply { isDaemon = true }.start()
    }

    private fun openManualSettings(id: PermId, quiet: Boolean = false) {
        val spec = PermCatalog.spec(id)
        val opened = PermissionCenter.openSettingsPage(activity, id)
        if (opened) {
            val hint = "请在打开的页面中开启「${spec.title}」，返回桌面后会自动重新检查"
            progressTv.text = hint
            if (!quiet) Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
        } else {
            val hint = "无法打开该权限的系统设置页（车机 ROM 可能裁掉了页面），请在应用管理中手动设置"
            progressTv.text = hint
            Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------ 串行运行时权限申请

    private fun startRuntimeBatches(batches: List<RuntimeBatch>) {
        runtimeQueue.clear()
        runtimeQueue.addAll(batches)
        pumpRuntimeQueue()
    }

    private fun pumpRuntimeQueue() {
        if (closed) return
        if (granting) return
        val next = runtimeQueue.poll()
        if (next == null) {
            activeRuntimeCode = null
            handler.postDelayed({ if (!closed) refreshStatuses(silent = true) }, 450)
            return
        }
        activeRuntimeCode = next.requestCode
        progressTv.text = "请在系统弹窗中允许「${next.label}」（若有多项权限将依次弹出）"
        try {
            activity.requestPermissions(next.permissions.toTypedArray(), next.requestCode)
        } catch (t: Throwable) {
            activeRuntimeCode = null
            Logx.w(LogTags.SETTING, "发起运行时权限申请失败", t)
            pumpRuntimeQueue()
        }
    }

    /**
     * 由 `MainActivity.onRequestPermissionsResult` 转发；返回 true 表示该 requestCode 属于本面板。
     */
    fun handleRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != activeRuntimeCode) return false
        activeRuntimeCode = null
        handler.postDelayed({ pumpRuntimeQueue() }, 350)
        return true
    }

    private fun setGrantButtonsEnabled(enabled: Boolean) {
        grantAllBtn.isEnabled = enabled
        grantRequiredBtn.isEnabled = enabled
        updateHeader()
        val alpha = if (enabled) 1f else 0.55f
        grantAllBtn.alpha = alpha
        grantRequiredBtn.alpha = alpha
    }

    companion object {
        const val PANEL_W = 1380
        const val PANEL_H = 900
        private const val RESUME_RECHECK_DELAY_MS = 380L
        private const val AUTO_CLOSE_ALL_READY_MS = 2_500L
    }
}
