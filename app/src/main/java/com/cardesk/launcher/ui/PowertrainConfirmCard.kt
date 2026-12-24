package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.vehicle.powertrain.PowertrainDecision
import com.cardesk.launcher.vehicle.powertrain.PowertrainService
import com.cardesk.launcher.vehicle.powertrain.PowertrainState
import com.cardesk.launcher.vehicle.powertrain.PowertrainType

/**
 * 首启「车辆动力类型确认」卡片。
 *
 * ## 为什么做成无遮罩的小卡片而不是模态弹窗
 *
 * 判型是后台 13 秒窗口，没判出来时**绝不能把用户锁死在首屏**：
 * 这张卡只占右上角一小块（x=1040..1860, y=120..570），外面不加半透明遮罩，
 * 桌面滑动、Dock、设置入口全部照常可点；点「稍后再说」立即收起本卡片。
 */
class PowertrainConfirmCard(
    context: Context,
    private val pal: Palette,
    private val onClosed: () -> Unit,
) : FrameLayout(context) {

    private val statusTv: TextView
    private val localBtn: TextView
    private val cloudBtn: TextView
    private val listener: (PowertrainState) -> Unit

    /** 每秒刷新一次进度文案；dismiss / detach 时必须 removeCallbacks 停掉。 */
    private val tickRunnable: Runnable = object : Runnable {
        override fun run() {
            if (parent == null) return
            refreshStatusText()
            if (PowertrainService.isLocalSampling()) postDelayed(this, 1_000L)
        }
    }

    init {
        // 卡片本身消费触摸，避免点到卡片空白处穿透触发底下的桌面图标。
        isClickable = true
        background = Ui.round(pal.surfaceStrong, 26f, 2f, pal.accent).apply {
            setAlpha(248)
        }
        elevation = 12f
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(34, 26, 34, 26)
        }
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        col.addView(
            Ui.text(context, "确认车辆动力类型（纯电 / 增程）", 27f, pal.text, true),
            LinearLayout.LayoutParams(-1, -2),
        )
        statusTv = Ui.text(
            context,
            "识别前仅显示通用车况（SOC / 胎压 / 空调等），不显示燃油与增程专属项。",
            19f,
            pal.textDim,
            false,
        ).apply { setLineSpacing(6f, 1.15f) }
        col.addView(statusTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        cloudBtn = button("根据云端信号区分（未登录则提示）", primary = true)
        col.addView(cloudBtn, rowLp(top = 20))
        cloudBtn.setOnClickListener { runCloudDetect() }

        val pair = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val bevBtn = button("我是纯电版", primary = false)
        val reevBtn = button("我是增程版", primary = false)
        pair.addView(bevBtn, LinearLayout.LayoutParams(0, 66, 1f).apply { rightMargin = 12 })
        pair.addView(reevBtn, LinearLayout.LayoutParams(0, 66, 1f).apply { leftMargin = 12 })
        col.addView(pair, rowLp(top = 12))
        bevBtn.setOnClickListener { chooseManual(PowertrainType.BEV) }
        reevBtn.setOnClickListener { chooseManual(PowertrainType.REEV) }

        val bottom = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        localBtn = button("再采集一次（13s）", primary = false)
        val laterBtn = button("稍后再说", primary = false)
        bottom.addView(localBtn, LinearLayout.LayoutParams(0, 60, 1f).apply { rightMargin = 12 })
        bottom.addView(laterBtn, LinearLayout.LayoutParams(0, 60, 1f).apply { leftMargin = 12 })
        col.addView(bottom, rowLp(top = 12))
        localBtn.setOnClickListener { runLocalDetect() }
        laterBtn.setOnClickListener {
            PowertrainService.cardDismissedThisProcess = true
            dismiss()
        }

        listener = { st ->
            if (st.isKnown) {
                statusTv.text = "已确认为${st.type.label}（${st.source.label}）"
                dismiss()
            }
        }
        PowertrainService.addListener(listener)
        refreshStatusText()
        tickProgress()
    }

    private fun tickProgress() {
        removeCallbacks(tickRunnable)
        postDelayed(tickRunnable, 1_000L)
    }

    fun refreshStatusText() {
        val st = PowertrainService.current(context)
        statusTv.text = buildString {
            if (PowertrainService.isLocalSampling()) {
                append("正在本地采集车辆信号（剩余约 ${PowertrainService.localSamplingRemainingSec()} 秒）…\n")
            } else if (PowertrainService.isCloudSampling()) {
                append("正在从云端拉取原始车况信号，请稍候…\n")
            } else if (st.isKnown) {
                append("当前：${st.type.label}（${st.source.label}）\n")
            } else {
                append("尚未判定动力类型。可以手动选择、云端辅助，或再采集一次本地信号。\n")
            }
            val cur = PowertrainService.lastReasonSummary()
            if (cur != "尚未执行判型") append(cur.take(72))
        }
    }

    private fun chooseManual(type: PowertrainType) {
        PowertrainService.setManual(context, type)
        Toast.makeText(context, "已设为${type.label}版，门控立即生效", Toast.LENGTH_LONG).show()
        dismiss()
    }

    private fun runCloudDetect() {
        if (PowertrainService.isCloudSampling()) {
            Toast.makeText(context, "云端识别正在请求中…", Toast.LENGTH_SHORT).show()
            return
        }
        refreshStatusText()
        PowertrainService.detectFromCloud(context) { d: PowertrainDecision, _: PowertrainState ->
            Toast.makeText(context, d.reason, Toast.LENGTH_LONG).show()
            refreshStatusText()
        }
    }

    private fun runLocalDetect() {
        if (PowertrainService.isLocalSampling()) {
            Toast.makeText(context, "本地信号正在采集中…", Toast.LENGTH_SHORT).show()
            return
        }
        refreshStatusText()
        tickProgress()
        PowertrainService.startLocalDetection(context, userInitiated = true) { d, _ ->
            Toast.makeText(context, if (d.isDecisive) d.reason else "仍未判出：" + d.reason, Toast.LENGTH_LONG).show()
            refreshStatusText()
        }
    }

    fun dismiss() {
        removeCallbacks(tickRunnable)
        PowertrainService.removeListener(listener)
        if (parent is android.view.ViewGroup) {
            (parent as android.view.ViewGroup).removeView(this)
        }
        onClosed()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tickRunnable)
        PowertrainService.removeListener(listener)
        super.onDetachedFromWindow()
    }

    private fun button(text: String, primary: Boolean): TextView =
        Ui.text(context, text, 22f, if (primary) pal.accentInk else pal.text, true).apply {
            gravity = Gravity.CENTER
            background = Ui.round(if (primary) pal.accent else pal.surface, 16f, if (primary) 0f else 1.5f, pal.accent)
            isClickable = true
        }

    private fun rowLp(top: Int): LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, 66).apply {
        topMargin = top
    }
}
