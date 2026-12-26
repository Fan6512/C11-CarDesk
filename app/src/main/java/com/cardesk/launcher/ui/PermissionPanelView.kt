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
 * 启动仅自查。批量处理仅包含确认缺失；待确认项逐项复核。
 * 已连接且用户授权的 ADB 只补开发权限，普通权限走系统窗口或设置页。
 * 关闭面板不再发起新的授权操作，已在途操作仍须正常完成回查。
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
            refreshStatuses(silent = false)
        } else {
            renderList()
            updateHeader()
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
            channelLabelCached.isNotEmpty() -> "$channelLabelCached · $adbState（仅补开发权限；其他权限通过系统窗口）"
            else -> "$adbState · ADB 未连接。请先在 ADB 调试页主动连接；普通权限可直接走系统窗口/设置页。"
        }
        updateAutoCheckBtn()
        val missingRequired = PermCatalog.deniedIds(statuses, PermTier.REQUIRED).size
        grantRequiredBtn.alpha = if (missingRequired > 0 && !granting) 1f else 0.45f
        grantAllBtn.text = when {
            granting -> "正在处理并回查授权…"
            PermCatalog.allConfirmed(statuses) -> "权限已全部确认"
            PermCatalog.deniedIds(statuses).isEmpty() -> "重新检查待确认项"
            else -> "处理确认缺失（${PermCatalog.deniedIds(statuses).size} 项）"
        }
    }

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
            if (st.granted) "已授权" else if (st.unconfirmed) "待确认" else "未授予",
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
            val goBtn = button(if (st.unconfirmed) "复核/授权" else "去授权", primary = true, width = 150, height = 60) {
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
        if (!silent) {
            progressTv.text = "正在后台检查权限状态…"
            com.cardesk.launcher.vehicle.leap.LeapIo.requestLogReadRetry()
        }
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
                if (PermCatalog.allConfirmed(statuses) && !notifiedAllReady) {
                    notifiedAllReady = true
                    Toast.makeText(context, "所有权限均已就绪", Toast.LENGTH_SHORT).show()
                }
            }
        }, "perm-center-check").apply { isDaemon = true }.start()
    }

    private fun scheduleAutoCloseIfReady() {
        handler.postDelayed({
            if (!closed && !granting && PermCatalog.allConfirmed(statuses)) close()
        }, AUTO_CLOSE_ALL_READY_MS)
    }

    private fun grantAll(requiredOnly: Boolean) {
        if (granting || closed || activeRuntimeCode != null || runtimeQueue.isNotEmpty()) return
        val ids = if (requiredOnly) {
            PermCatalog.deniedIds(statuses, PermTier.REQUIRED)
        } else {
            PermCatalog.deniedIds(statuses)
        }
        if (ids.isEmpty()) {
            refreshStatuses(silent = false)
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

    /** 用户主动发起后，仅借已连接 ADB 回查；其余权限走系统窗口。 */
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
                    shouldContinue = { !closed },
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

                val stillMissing = PermCatalog.deniedIds(statuses).filter { it in ids }
                val stillUnknown = PermCatalog.unconfirmedIds(statuses).filter { it in ids }
                if (stillUnknown.isNotEmpty() && stillMissing.isEmpty()) {
                    progressTv.text = "授权结果待确认：" + stillUnknown.joinToString("、") { PermCatalog.spec(it).title }
                    return@post
                }
                if (stillMissing.isEmpty() && ids.all { id -> statuses.any { st -> st.id == id && st.granted } }) {
                    progressTv.text = "所选权限均已就绪"
                    scheduleAutoCloseIfReady()
                    return@post
                }
                val batches = PermCatalog.runtimeBatches(stillMissing)
                if (batches.isNotEmpty()) {
                    startRuntimeBatches(batches)
                } else if (single && stillMissing.isNotEmpty()) {
                    // 单项确认缺失且无运行时弹窗时走系统设置页。
                    openManualSettings(stillMissing.first(), quiet = true)
                } else {
                    val titles = stillMissing.map { PermCatalog.spec(it).title }.joinToString("、")
                    if (titles.isNotEmpty()) progressTv.text = "仍需手动处理：$titles（待确认项请单独复核）"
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
