package com.cardesk.launcher.ui.dialogs

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.pressFeedback
import com.cardesk.launcher.vehicle.leap.EnergyMode

/**
 * 能量模式面板（增程车：极限纯电 / 纯电优先 / 燃油优先）。
 *
 * ## 为什么不是驾驶模式面板
 *
 * 那台增程 C11 上「驾驶模式」功能号 `570491136` 读回来是 253（厂商的读失败哨兵），
 * 所以原来点状态栏那一格弹出来的驾驶模式面板**三项里没有一项是车上真能用的**，
 * 点哪个都只会得到一句失败提示。真正能用、且有状态键（`strCar1609`）的是
 * **能量模式**，所以那一格改成点开本面板。
 *
 * ## 版式
 *
 * 沿用驾驶模式面板同一套语言（`DialogSheet` + 三张 232×138 卡片）：
 * 标题 28 + 右上 `×`；一行「ⓘ 当前模式：xx」；三张卡（36px 线稿图标 + 20px 标签
 * + 一行 15px 说明）；页脚「关闭」主按钮。
 *
 * 选中 = accent 12% 底 + 3px accent 描边，切换成功后面板自己重绘选中态。
 *
 * 真正的写车在 [com.cardesk.launcher.vehicle.leap.LeapActuator.energyMode]，
 * 面板只负责交互：点击 → `onSwitch(标签)`，结果由 [showResult] 回填。
 */
class EnergyModeDialog(
    context: Context,
    pal: Palette,
    initialLabel: String?,
    private val onSwitch: (String) -> Unit,
) : DialogSheet(context, pal, PANEL_W, PANEL_H, "能量模式", PANEL_LEFT, PANEL_TOP) {

    /** 三张卡的顺序按用户口述：极限纯电 → 纯电优先 → 燃油优先。 */
    private val modes: List<String> = listOf(
        EnergyMode.LABEL_EV_EXTREME,
        EnergyMode.LABEL_EV,
        EnergyMode.LABEL_FUEL,
    )

    private var currentLabel: String? = initialLabel
    private var pendingLabel: String? = null
    private var busy = false

    private val status: TextView = Ui.text(context, "", 16f, pal.textDim)
    private val chips = ArrayList<Pair<FrameLayout, String>>()

    init {
        body.addView(
            Ui.text(context, panelTitle, 28f, pal.text, bold = true),
            Ui.frame(-2, 44, Gravity.TOP or Gravity.START, 38, 24),
        )
        body.addView(
            Ui.text(context, "✕", 24f, pal.textDim).apply {
                gravity = Gravity.CENTER
                pressFeedback()
                setOnClickListener { onClose?.invoke() }
            },
            Ui.frame(40, 40, Gravity.TOP or Gravity.END, 0, 26).apply { rightMargin = 26 },
        )

        // 状态胶囊：`ⓘ 当前模式：xx`（与驾驶模式面板同一位置 / 同一条底）
        val statusRow = FrameLayout(context).apply {
            background = Ui.round(tint(pal.text, 0x0F), 25f)
        }
        body.addView(statusRow, Ui.frame(742, 48, Gravity.TOP or Gravity.START, 38, 103))
        statusRow.addView(
            Ui.text(context, "ⓘ", 16f, pal.textFaint).apply { gravity = Gravity.CENTER },
            Ui.frame(20, 20, Gravity.CENTER_VERTICAL or Gravity.START, 16, 0),
        )
        statusRow.addView(
            status.apply { gravity = Gravity.CENTER_VERTICAL },
            Ui.frame(672, -2, Gravity.CENTER_VERTICAL or Gravity.START, 44, 0),
        )

        modes.forEachIndexed { index, label ->
            val card = buildCard(label)
            paintCard(card, label == currentLabel)
            card.setOnClickListener { request(label) }
            card.pressFeedback()
            chips += card to label
            val left = GRID_LEFT + index * (CARD_W + CARD_GAP)
            body.addView(card, Ui.frame(CARD_W, CARD_H, Gravity.TOP or Gravity.START, left, GRID_TOP))
        }

        val close = Ui.text(context, "关闭", 16f, pal.accentInk, bold = true).apply {
            background = Ui.round(pal.accent, 20f)
            gravity = Gravity.CENTER
            pressFeedback()
            setOnClickListener { onClose?.invoke() }
        }
        body.addView(close, Ui.frame(179, 56, Gravity.TOP or Gravity.START, 600, FOOTER_TOP))

        refreshStatus()
    }

    /** 一张卡：36px 图标 + 20px 模式名 + 15px 一行说明。 */
    private fun buildCard(label: String): FrameLayout = FrameLayout(context).apply {
        background = Ui.round(tint(pal.text, 0x0C), 20f)
        addView(ModeIcon(context, label), Ui.frame(36, 36, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 26))
        addView(
            Ui.text(context, label, 20f, pal.text, bold = true).apply {
                gravity = Gravity.CENTER
                setSingleLine(true)
            },
            Ui.frame(-1, 28, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 74),
        )
        addView(
            Ui.text(context, hintFor(label), 14f, pal.textFaint).apply {
                gravity = Gravity.CENTER
                setSingleLine(true)
            },
            Ui.frame(-1, 22, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 104),
        )
    }

    private fun request(label: String) {
        if (busy) return
        if (label == currentLabel) {
            status.text = "当前已经是$label"
            return
        }
        busy = true
        pendingLabel = label
        setStatus("正在切换到「$label」…", pal.textDim)
        setChipsEnabled(false)
        onSwitch(label)
    }

    /** 写车结果（主线程回调）。 */
    fun showResult(ok: Boolean, message: String) {
        busy = false
        setChipsEnabled(true)
        val wasActive = chips.map { (_, label) -> label == currentLabel }
        pendingLabel?.let { if (ok) currentLabel = it }
        pendingLabel = null
        setStatus(message, if (ok) pal.accent else DANGER_TEXT)
        chips.forEachIndexed { index, (card, label) ->
            animateCardState(card, wasActive[index], label == currentLabel)
            if (label == currentLabel) Motion.bump(card)
        }
    }

    /**
     * 车机没回执时把标签**乐观**落到面板上（状态栏同理由宿主更新）：
     * 零跑的车控广播只收不回，等不到回读就会永远停在「正在切换」。
     */
    fun acceptOptimistic(label: String) {
        val wasActive = chips.map { (_, l) -> l == currentLabel }
        currentLabel = label
        chips.forEachIndexed { index, (card, l) ->
            animateCardState(card, wasActive[index], l == label)
            if (l == label) Motion.bump(card)
        }
        refreshStatus()
    }

    private fun setStatus(text: String, color: Int) {
        if (status.text != text) Motion.nudge(status)
        status.text = text
        status.setTextColor(color)
    }

    private fun setChipsEnabled(enabled: Boolean) {
        val target = if (enabled) 1f else BUSY_ALPHA
        chips.forEach { (card, _) ->
            card.isEnabled = enabled
            ValueAnimator.ofFloat(card.alpha, target).apply {
                duration = MotionSpec.STATE_BUMP_DURATION
                interpolator = Motion.STANDARD
                addUpdateListener { card.alpha = it.animatedValue as Float }
                start()
            }
        }
    }

    private fun paintCard(card: FrameLayout, active: Boolean) {
        val drawable = card.background as? GradientDrawable
        if (active) {
            drawable?.setColor(pal.withAlpha(pal.accent, 0x1A))
            drawable?.setStroke(3, pal.accent)
        } else {
            drawable?.setColor(tint(pal.text, 0x0A))
            drawable?.setStroke(0, 0)
        }
        val label = card.getChildAt(1) as? TextView ?: return
        label.setTextColor(if (active) pal.accent else pal.text)
    }

    private fun animateCardState(card: FrameLayout, fromActive: Boolean, toActive: Boolean) {
        val fromFill = if (fromActive) pal.withAlpha(pal.accent, 0x1A) else tint(pal.text, 0x0A)
        val toFill = if (toActive) pal.withAlpha(pal.accent, 0x1A) else tint(pal.text, 0x0A)
        val fromText = if (fromActive) pal.accent else pal.text
        val toText = if (toActive) pal.accent else pal.text
        val label = card.getChildAt(1) as? TextView
        Motion.animateProgress(
            card,
            MotionSpec.STATE_BUMP_DURATION,
            onEnd = {
                val drawable = card.background as? GradientDrawable
                if (toActive) drawable?.setStroke(3, pal.accent) else drawable?.setStroke(0, 0)
            },
        ) { t ->
            val drawable = card.background as? GradientDrawable
            drawable?.setColor(MotionSpec.lerpColor(fromFill, toFill, t))
            drawable?.setStroke(
                if (toActive) (3 * t).toInt().coerceAtLeast(1) else (3 * (1 - t)).toInt(),
                pal.accent,
            )
            label?.setTextColor(MotionSpec.lerpColor(fromText, toText, t))
        }
    }

    private fun refreshStatus() {
        val label = currentLabel
        status.text = if (label == null) "当前模式：读不到（选一个试试）" else "当前模式：$label"
        status.setTextColor(pal.textDim)
    }

    private fun tint(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /** 一句话说明，避免三项看着只是三个名字。 */
    private fun hintFor(label: String): String = when (label) {
        EnergyMode.LABEL_EV_EXTREME -> "尽量不启动发动机"
        EnergyMode.LABEL_EV -> "先用电，需要时用油"
        EnergyMode.LABEL_FUEL -> "发动机优先，便于保电"
        else -> ""
    }

    /**
     * 卡片图标（36×36 线稿）：
     * - 极限纯电：满格电池 + 闪电；
     * - 纯电优先：半格电池 + 闪电；
     * - 燃油优先：油箱。
     */
    private class ModeIcon(context: Context, private val label: String) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Skin.TEXT_DIM
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.save()
            canvas.translate((w - 36f) / 2f, (h - 36f) / 2f)
            when (label) {
                EnergyMode.LABEL_FUEL -> {
                    // 油箱：圆角矩形 + 右侧油枪口 + 半格液面
                    canvas.drawRoundRect(RectF(6f, 10f, 28f, 28f), 3f, 3f, paint)
                    canvas.drawLine(28f, 15f, 32f, 19f, paint)
                    canvas.drawLine(32f, 19f, 32f, 24f, paint)
                    canvas.drawLine(8f, 22f, 26f, 22f, paint)
                }
                EnergyMode.LABEL_EV -> {
                    // 半格电池 + 闪电（纯电优先：还有油可以兜底，所以不用满格）
                    canvas.drawRoundRect(RectF(5f, 10f, 30f, 28f), 4f, 4f, paint)
                    canvas.drawLine(30f, 16f, 33f, 16f, paint)
                    canvas.drawLine(33f, 16f, 33f, 22f, paint)
                    canvas.drawLine(33f, 22f, 30f, 22f, paint)
                    canvas.drawLine(9f, 22f, 9f, 22f, paint)
                    canvas.drawLine(9f, 17f, 15f, 17f, paint)
                    val bolt = Path().apply {
                        moveTo(20f, 12f); lineTo(16f, 19f); lineTo(20f, 19f)
                        lineTo(18f, 26f); lineTo(24f, 17f); lineTo(20f, 17f); close()
                    }
                    canvas.drawPath(bolt, paint)
                }
                else -> {
                    // 极限纯电：满格电池（四格全亮）
                    canvas.drawRoundRect(RectF(5f, 10f, 30f, 28f), 4f, 4f, paint)
                    canvas.drawLine(30f, 16f, 33f, 16f, paint)
                    canvas.drawLine(33f, 16f, 33f, 22f, paint)
                    canvas.drawLine(33f, 22f, 30f, 22f, paint)
                    for (i in 0 until 4) {
                        val left = 9f + i * 5f
                        canvas.drawRect(left, 14f, left + 3.2f, 24f, paint)
                    }
                }
            }
            canvas.restore()
        }
    }

    private companion object {
        const val PANEL_W = 817
        const val PANEL_H = 430
        const val PANEL_LEFT = 551
        const val PANEL_TOP = 325
        const val GRID_LEFT = 39
        const val GRID_TOP = 168
        const val CARD_W = 232
        const val CARD_H = 138
        const val CARD_GAP = 23
        const val FOOTER_TOP = 337
        const val BUSY_ALPHA = 0.4f
        val DANGER_TEXT: Int = 0xFFE05B5B.toInt()
    }
}
