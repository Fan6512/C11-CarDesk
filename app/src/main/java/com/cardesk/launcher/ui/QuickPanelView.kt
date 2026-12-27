package com.cardesk.launcher.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.CarImageStore
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.QuickActions
import com.cardesk.launcher.core.QuickPanelStore
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.display.BrightnessControl
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.VolumeControl
import com.cardesk.launcher.ui.widget.LevelSliderView
import com.cardesk.launcher.vehicle.VehicleInfo
import kotlin.math.abs

/**
 * 快捷车控面板（设计稿 v2，第 276 轮）：主页单指下滑拉出来的控制中心。
 *
 * ## 版面（1920×1080 设计坐标）
 *
 * 设计稿画在 1920×720 上，面板高 600；这台车机是 1080，纵向等比 ×1.5 → **900**。
 * 左右两栏沿用设计稿的 900/900（1920 宽没变，只有高度变了），中间 40。
 *
 * ```
 * ┌────────────── 面板 1920×900，底部圆角 36 ──────────────┐
 * │ 100 padding                                            │
 * │  左 900                        右 900                  │
 * │  车辆控制（标题 56）           车辆信息（标题 56）        │
 * │  驾驶模式条 96                 车模卡 380（长按换图）     │
 * │  4×2 宫格 144/卡              3×2 信息 105/格           │
 * │  亮度/音量 441×132 两张        说明 26                   │
 * │  6 个快捷胶囊 96                                        │
 * │ 24 padding                                             │
 * └────────────────────────────────────────────────────────┘
 * ```
 *
 * 面板底边 900，Dock 顶 948（1080 - 132）→ **间隔 48，Dock 完整露出**。
 *
 * ## 两张滑杆
 *
 * 亮度/音量都走「能控才给滑块」：探测结论是只读就画虚线，点一下跳系统设置。
 * 写值与轮询全在 [BrightnessControl] / [VolumeControl] 里，本类只负责把值画出来。
 *
 * ## 编辑态
 *
 * P0 **不接**（设计稿里的增删排序留给 P1）：这一版的目标是手感与真实可控性上车验证。
 * 所以标题行没有「编辑」按钮 —— 不做假按钮比先放一个点了没反应的按钮好。
 */
class QuickPanelView(
    context: Context,
    private val pal: Palette,
    private val prefs: Prefs,
    private val store: QuickPanelStore,
) : FrameLayout(context) {

    // ------------------------------------------------------------------ 对外回调

    /** 面板要关掉（点遮罩 / 上滑 / 内部按钮）。宿主负责摘层。 */
    var onClose: (() -> Unit)? = null

    /** 执行一个车控（宿主接现有 `CarCtlRunner` 通道）。 */
    var onControl: ((String) -> Unit)? = null

    /** 长按车模：宿主弹「选择图片 / 恢复默认」。 */
    var onRequestVehicleImage: (() -> Unit)? = null

    /** 轻提示。 */
    var onToast: ((String) -> Unit)? = null

    /** 亮度只读时点滑杆：宿主跳系统设置页。 */
    var onOpenSystemBrightness: (() -> Unit)? = null

    /**
     * 要进编辑态（2.0.45）：长按宫格 / 胶囊 / 信息格的标题或任意一项。
     *
     * 参数是打开时落在哪个 tab（车控 / 胶囊 / 信息），让用户长按哪个就编辑哪一组。
     */
    var onRequestEdit: ((QuickPanelEditor.Tab) -> Unit)? = null

    // ------------------------------------------------------------------ 内部状态

    private val card: FrameLayout
    private val handler = Handler(Looper.getMainLooper())

    private val volume = VolumeControl(context)
    private val brightness = BrightnessControl(context)
    private val carImages = CarImageStore(context)

    private lateinit var brightnessSlider: LevelSliderView
    private lateinit var volumeSlider: LevelSliderView
    private lateinit var stage: CarStageView
    private lateinit var modeTitle: TextView
    private lateinit var modeValue: TextView
    private val tileViews = ArrayList<QuickTileView>()
    private val infoViews = ArrayList<QuickInfoView>()
    private val pillViews = ArrayList<QuickPillView>()

    private var info: VehicleInfo? = null
    private var closed = false

    /** 亮/音量自检只打一次（2.0.59：定位「亮度空白 / 音量拖不动」到底卡在哪一环）。 */
    private var levelDiagLogged = false

    // 上滑收起（跟手）用
    private var grabDownX = 0f
    private var grabDownY = 0f
    private var grabTaken = false
    private val grabVelocity = VelocityTracker.obtain()

    /** 轮询（面板可见时 700ms 一次，见 [BrightnessControl.POLL_MS] 的口径）。 */
    private val poll = object : Runnable {
        override fun run() {
            syncLevels()
            handler.postDelayed(this, POLL_MS)
        }
    }

    init {
        setBackgroundColor(pal.scrim)
        isClickable = true
        setOnClickListener { requestClose() }

        card = FrameLayout(context).apply {
            background = panelBackground()
            isClickable = true
            setOnClickListener { /* 吃掉点击，别穿透到遮罩 */ }
        }
        addView(
            card,
            FrameLayout.LayoutParams(Design.W.toInt(), PANEL_H.toInt()).apply { gravity = Gravity.TOP },
        )

        buildBody(context)
        applyVehicleImage()
        // 初始就收在屏幕上方：addView 到 playOpen 之间若有一帧绘制，不能先闪面板
        setProgress(1f)
    }

    // ------------------------------------------------------------------ 构建

    private fun panelBackground() = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        // 2.0.79：底板用弹层调色板的面色（pal.surface 已按 dialogOpacity 缩过 alpha）——
        // 与设置页 / 弹窗 / 抽屉同一档透明度，不再写死 `Palettes.sheet` 的 100% 实色。
        setColor(pal.surface)
        cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, CORNER, CORNER, CORNER, CORNER)
        setStroke(1, pal.stroke)
    }

    private fun buildBody(ctx: Context) {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(40, 100, 40, 24)
        }
        card.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(left, Ui.linear(900, LayoutParams.MATCH_PARENT))

        val right = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(right, Ui.linear(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = 40 })

        buildLeft(ctx, left)
        buildRight(ctx, right)
    }

    private fun buildLeft(ctx: Context, col: LinearLayout) {
        col.addView(
            sectionHeader(ctx, "车辆控制", QuickPanelEditor.Tab.CONTROLS),
            Ui.linear(LayoutParams.MATCH_PARENT, 56),
        )

        // —— 驾驶模式条
        val mode = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.surface, Shape.CARD, 1f, pal.stroke)
            setPadding(24, 0, 24, 0)
            isClickable = true
        }
        modeTitle = Ui.text(ctx, "驾驶模式", 22f, pal.textDim)
        modeValue = Ui.text(ctx, "--", 30f, pal.text, bold = true)
        val modeIcon = ModeIconView(ctx, pal)
        mode.addView(modeIcon, Ui.linear(52, 52))
        val modeTexts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        modeTexts.addView(modeTitle, Ui.linear(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        modeTexts.addView(modeValue, Ui.linear(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        mode.addView(modeTexts, Ui.linear(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = 16 })
        col.addView(mode, Ui.linear(LayoutParams.MATCH_PARENT, 96).apply { topMargin = 18 })

        // —— 4×2 宫格
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val ids = store.controls.take(QuickPanelStore.MAX_CONTROLS)
        for (row in 0 until 2) {
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 4) {
                val index = row * 4 + i
                val id = ids.getOrNull(index)
                val tile = QuickTileView(ctx, pal)
                if (id != null) {
                    val def = SceneQuickControls.defOf(id)
                    tile.setControl(id, def?.label ?: id, glyphFor(id))
                    tile.onClick = { fireControl(id) }
                    // 长按进编辑态（2.0.45）：熟手比点「编辑」快一步
                    tile.setOnLongClickListener {
                        onRequestEdit?.invoke(QuickPanelEditor.Tab.CONTROLS)
                        true
                    }
                    tileViews.add(tile)
                } else {
                    // 不足 8 个时留一个弱化的「空位」，比空白好读
                    tile.setEmpty()
                }
                line.addView(tile, Ui.linear(0, 144, 1f).apply { if (i < 3) rightMargin = 18 })
            }
            grid.addView(line, Ui.linear(LayoutParams.MATCH_PARENT, 144).apply { if (row == 0) bottomMargin = 18 })
        }
        col.addView(grid, Ui.linear(LayoutParams.MATCH_PARENT, 306).apply { topMargin = 18 })

        // —— 两张滑杆（设计稿定案：只留亮度 + 音量）
        val sliders = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val specs = store.sliders.take(2)
        val sliderViews = specs.map { spec ->
            LevelSliderView(ctx).apply {
                palette = pal
                when (spec) {
                    QuickPanelStore.SliderSpec.BRIGHTNESS -> {
                        label = "屏幕亮度"
                        glyph = LevelSliderView.Glyph.BRIGHTNESS
                        snapSteps = 100
                        // 2.0.79：和标准安卓亮度条一样，拖动中就按 1% 一档写系统。
                        onProgress = { p -> applyBrightness(p) }
                        onCommit = { p ->
                            applyBrightness(p)
                            syncLevels()
                        }
                        // 写失败被画成只读时，点一下清标记再试一次（长按才去系统授权页）。
                        onLockedTap = {
                            brightness.resetWriteFailed()
                            onToast?.invoke("再试一次…")
                            syncLevels()
                        }
                    }
                    QuickPanelStore.SliderSpec.VOLUME -> {
                        label = "媒体音量"
                        glyph = LevelSliderView.Glyph.VOLUME
                        // 拖动中按档位写 AudioManager，松手再对齐一次。
                        onProgress = { p -> applyVolume(p) }
                        onCommit = { p ->
                            applyVolume(p)
                            syncLevels()
                        }
                        onLockedTap = {
                            volume.resetWriteFailed()
                            onToast?.invoke("再试一次…")
                            syncLevels()
                        }
                    }
                }
            }
        }
        brightnessSlider = sliderViews.find { it.glyph == LevelSliderView.Glyph.BRIGHTNESS } ?: LevelSliderView(ctx)
        volumeSlider = sliderViews.find { it.glyph == LevelSliderView.Glyph.VOLUME } ?: LevelSliderView(ctx)

        // 长按亮度滑杆 → 系统「修改系统设置」授权页（2.0.59）。
        // 点击已经改成「再试一次」，所以授权入口挪到长按，避免误触跳走。
        brightnessSlider.setOnLongClickListener {
            onOpenSystemBrightness?.invoke()
            true
        }

        sliderViews.forEachIndexed { i, v ->
            sliders.addView(v, Ui.linear(0, 132, 1f).apply { if (i > 0) leftMargin = 18 })
        }
        col.addView(sliders, Ui.linear(LayoutParams.MATCH_PARENT, 132).apply { topMargin = 18 })

        // —— 6 个快捷胶囊
        val pills = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val pillIds = store.pills.take(QuickPanelStore.MAX_PILLS)
        pillIds.forEachIndexed { i, id ->
            val pill = QuickPillView(ctx, pal).apply {
                setControl(id, pillLabel(id), glyphFor(id))
                onClick = { fireControl(id) }
                setOnLongClickListener {
                    onRequestEdit?.invoke(QuickPanelEditor.Tab.PILLS)
                    true
                }
            }
            pillViews.add(pill)
            pills.addView(pill, Ui.linear(0, 96, 1f).apply { if (i < pillIds.size - 1) rightMargin = 12 })
        }
        col.addView(pills, Ui.linear(LayoutParams.MATCH_PARENT, 96).apply { topMargin = 18 })
    }

    private fun buildRight(ctx: Context, col: LinearLayout) {
        col.addView(
            sectionHeader(ctx, "车辆信息", QuickPanelEditor.Tab.INFOS),
            Ui.linear(LayoutParams.MATCH_PARENT, 56),
        )

        stage = CarStageView(ctx, pal).apply {
            onLongPress = { onRequestVehicleImage?.invoke() }
            onClick = { onRequestVehicleImage?.invoke() }
            hintSeen = store.carHintSeen
        }
        col.addView(stage, Ui.linear(LayoutParams.MATCH_PARENT, 380).apply { topMargin = 18 })

        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val specs = store.infos.take(QuickPanelStore.MAX_INFOS)
        val rows = ((specs.size + 2) / 3).coerceAtLeast(1)
        for (r in 0 until rows) {
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val index = r * 3 + c
                val spec = specs.getOrNull(index)
                val cell = QuickInfoView(ctx, pal)
                if (spec != null) {
                    cell.setSpec(spec.label, spec.unit)
                    cell.setOnLongClickListener {
                        onRequestEdit?.invoke(QuickPanelEditor.Tab.INFOS)
                        true
                    }
                    infoViews.add(cell)
                } else {
                    cell.setEmpty()
                }
                line.addView(cell, Ui.linear(0, 105, 1f).apply { if (c < 2) rightMargin = 18 })
            }
            grid.addView(line, Ui.linear(LayoutParams.MATCH_PARENT, 105).apply { if (r < rows - 1) bottomMargin = 18 })
        }
        col.addView(grid, Ui.linear(LayoutParams.MATCH_PARENT, rows * 123 - 18).apply { topMargin = 18 })

        val note = Ui.text(ctx, "数据每秒刷新 · 读不到的项显示「--」，不用 0 冒充", 20f, pal.textFaint)
        col.addView(note, Ui.linear(LayoutParams.MATCH_PARENT, 26).apply { topMargin = 16 })
    }

    /**
     * 小节标题行：右边带一枚「编辑」（2.0.45）。
     *
     * 编辑态原来只有「长按卡片」这一条暗路 —— 车上没人会去试长按，
     * 所以把它做成**看得见的入口**：标题右侧常驻一个小胶囊。
     * 长按卡片仍然有效（熟手更快），两条路都通到同一个编辑器。
     */
    private fun sectionHeader(ctx: Context, text: String, tab: QuickPanelEditor.Tab): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            Ui.text(ctx, text, 40f, pal.text, bold = true),
            Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        val edit = Ui.text(ctx, "编辑", 20f, pal.textDim).apply {
            gravity = Gravity.CENTER
            background = Ui.round(pal.surfaceSoft, 999f, 1f, pal.stroke)
            isClickable = true
            setOnClickListener { onRequestEdit?.invoke(tab) }
        }
        row.addView(edit, Ui.linear(112, 48))
        return row
    }

    /** id → 图标，走共用的 [panelGlyphFor]（编辑器读同一份，严格一致）。 */
    private fun glyphFor(id: String): com.cardesk.launcher.core.CtlGlyph = panelGlyphFor(id)

    /**
     * 胶囊上的短标签（2.0.42）。
     *
     * 六个胶囊平分 900 宽（每个 141），图标占 26 + 左内距，留给文字约 88px ——
     * 20px 字号下只放得下 4 个字。「后视镜加热」5 个字在原版里被裁成「后视镜加」，
     * 实拍就是这么难看的。这里给**放不下的几项**配短名，其余沿用清单里的名字：
     * 短名仍然是用户认得出的说法（后视镜 / 360 / 童锁 / 窗锁），
     * 长名留给需要精确解释的地方（设置页、桌面卡片）。
     */
    private fun pillLabel(id: String): String = when (id) {
        SceneQuickControls.MIRROR_HEAT -> "后视镜"
        SceneQuickControls.MIRROR_FOLD -> "后视镜"
        SceneQuickControls.CAM_360 -> "360"
        SceneQuickControls.CHILD_LOCK -> "童锁"
        SceneQuickControls.WINDOW_LOCK -> "窗锁"
        SceneQuickControls.DEFROST_FRONT -> "前除霜"
        SceneQuickControls.DEFROST_REAR -> "后除霜"
        SceneQuickControls.WINDOWS_CLOSE -> "关窗"
        SceneQuickControls.WINDOWS_OPEN -> "透气"
        SceneQuickControls.HVAC_CIRC -> "内外循环"
        else -> QuickActions.defOf(id)?.shortLabel ?: SceneQuickControls.defOf(id)?.label ?: id
    }

    // ------------------------------------------------------------------ 数据

    // Uncalibrated bottom-layer values belong only to the info tiles, not VehicleInfo/control state.
    private var gearDisplay: String? = null
    private var speedDisplay: String? = null

    /** 用最新车辆状态刷新车控点亮与信息数值。 */
    fun refresh(state: VehicleInfo?, gearDisplay: String? = null, speedDisplay: String? = null) {
        info = state
        this.gearDisplay = gearDisplay
        this.speedDisplay = speedDisplay
        // 2.0.58：驾驶模式读不到时（这台车 AdaptAPI 恒 253）改用能量模式顶上，
        // 标题跟着换 —— 比固定写「驾驶模式 · --」诚实。
        val driveLabel = state?.driveModeLabel
        val energyLabel = state?.energyModeLabel
        modeTitle.text = if (driveLabel == null && energyLabel != null) "能量模式" else "驾驶模式"
        modeValue.text = driveLabel ?: energyLabel ?: "--"

        for (tile in tileViews) {
            val id = tile.controlId ?: continue
            val def = SceneQuickControls.defOf(id) ?: continue
            // 2.0.58：档位类（座椅加热）优先用车机回读的档位，读不到再用本地记忆值 ——
            // 以前「原车面板把座椅加热关了，桌面还亮着」就是只读了本地记忆值。
            val realLevel = when (id) {
                SceneQuickControls.SEAT_HEAT_DRIVER,
                SceneQuickControls.SEAT_HEAT_PASSENGER,
                -> runCatching {
                    com.cardesk.launcher.vehicle.leap.LeapStates.seatHeatLevel(
                        id == SceneQuickControls.SEAT_HEAT_DRIVER,
                    )
                }.getOrNull()

                else -> null
            }
            val on = if (def.kind == SceneQuickControls.Kind.LEVEL && realLevel != null) {
                realLevel > 0
            } else {
                SceneQuickControls.isOn(prefs, id)
            }
            tile.setOn(on)
            tile.status = when (def.kind) {
                SceneQuickControls.Kind.LEVEL -> {
                    val lv = realLevel ?: prefs.ctlInt(id, 0)
                    if (lv > 0) "$lv 档" else "关"
                }
                SceneQuickControls.Kind.TOGGLE -> if (on) "开" else "关"
                SceneQuickControls.Kind.RADIO -> if (on) "已选" else "—"
                SceneQuickControls.Kind.MOMENT -> ""
            }
        }
        for (pill in pillViews) {
            val id = pill.controlId ?: continue
            // 自动任务动作没有「开关状态」，胶囊常亮即可；车控项按实际状态点亮。
            pill.setOn(SceneQuickControls.defOf(id)?.let { SceneQuickControls.isOn(prefs, id) } ?: false)
        }
        bindInfoValues(state)
        syncLevels()
    }

    private fun bindInfoValues(state: VehicleInfo?) {
        val specs = store.infos.take(QuickPanelStore.MAX_INFOS)
        infoViews.forEachIndexed { i, view ->
            val spec = specs.getOrNull(i) ?: return@forEachIndexed
            val (value, unit) = valueOf(spec, state)
            view.setValue(value, unit)
        }
    }

    /**
     * 信息项取数。
     *
     * 读不到就 `--`（不用 0 冒充）。`-1` / `null` 都算读不到 —— 这是
     * [VehicleInfo] 既有约定（`odometerKm = -1` 表示没读到）。
     */
    private fun valueOf(spec: QuickPanelStore.InfoSpec, v: VehicleInfo?): Pair<String, String> {
        val unit = spec.unit
        if (v == null) return "--" to unit
        return when (spec) {
            QuickPanelStore.InfoSpec.RANGE ->
                (if (v.rangeKm >= 0) v.rangeKm.toString() else "--") to unit
            QuickPanelStore.InfoSpec.SOC -> (v.socPercent?.toString() ?: "--") to unit
            QuickPanelStore.InfoSpec.FUEL -> (v.fuelPercent?.toString() ?: "--") to unit
            QuickPanelStore.InfoSpec.FUEL_L -> (v.fuelLiters?.let { String.format("%.1f", it) } ?: "--") to unit
            QuickPanelStore.InfoSpec.TRIP -> {
                val km = v.tripSinceBootKm ?: v.tripKm
                (if (km != null && km >= 0) String.format("%.1f", km) else "--") to unit
            }
            QuickPanelStore.InfoSpec.ODO ->
                (if (v.odometerKm >= 0) String.format("%,d", v.odometerKm) else "--") to unit
            QuickPanelStore.InfoSpec.AVG_FUEL ->
                (v.avgFuelConsumption?.let { String.format("%.1f", it) } ?: "--") to unit
            // 这台车的通道里没有平均电耗；宁可 -- 也不拿油耗顶上
            QuickPanelStore.InfoSpec.AVG_KWH -> "--" to unit
            QuickPanelStore.InfoSpec.TIRE -> {
                // A minimum over four wheels requires all four values.
                val min = v.tires.takeIf { it.size == 4 && it.all { x -> x.isFinite() && x > 0 } }?.minOrNull()
                (if (min != null && min > 0) Math.round(min).toString() else "--") to unit
            }
            QuickPanelStore.InfoSpec.TEMP_IN -> (v.insideTempC?.takeIf { it.isFinite() }?.let { String.format("%.0f", it) } ?: "--") to unit
            QuickPanelStore.InfoSpec.TEMP_OUT -> (v.ambientTemp.takeIf { it.isFinite() }?.let { String.format("%.0f", it) } ?: "--") to unit
            QuickPanelStore.InfoSpec.AQI -> (v.aqiIndoor?.toString() ?: "--") to unit
            QuickPanelStore.InfoSpec.GEAR -> (gearDisplay ?: v.gear) to unit
            QuickPanelStore.InfoSpec.SPEED -> (speedDisplay ?: v.speedKmh.takeIf { it >= 0 }?.toString() ?: "--") to unit
            QuickPanelStore.InfoSpec.VOLT -> (v.batteryVoltage?.let { String.format("%.1f", it) } ?: "--") to unit
            QuickPanelStore.InfoSpec.MAINT -> (v.maintenanceKm?.let { String.format("%,d", it) } ?: "--") to unit
        }
    }

    /** 拖动中写一次亮度（1…100%）：直接 `Settings.System`，写完当场回读。 */
    private fun applyBrightness(p: Float): Boolean {
        val percent = Math.round(
            BrightnessControl.MIN_PERCENT +
                p * (BrightnessControl.MAX_PERCENT - BrightnessControl.MIN_PERCENT),
        ).toInt()
        val ok = brightness.setPercent(percent)
        if (::brightnessSlider.isInitialized) {
            val shown = brightness.percent() ?: percent
            brightnessSlider.valueText = if (ok) "$shown%" else "$shown% ›"
        }
        return ok
    }

    /** 拖动中写一次媒体音量：直接 `AudioManager.setStreamVolume`，写完当场回读。 */
    private fun applyVolume(p: Float): Boolean {
        val lv = volume.setFraction(p)
        if (::volumeSlider.isInitialized) {
            volumeSlider.valueText = when {
                lv == null -> "--"
                volume.writeFailed -> "${lv.level}/${lv.max} ›"
                lv.muted -> "静音"
                else -> "${lv.level}/${lv.max}"
            }
        }
        return lv != null && !volume.writeFailed
    }

    /**
     * 用系统真实值刷新两张滑杆（拖动中不覆盖滑块位置）。
     *
     * 2.0.79：亮度/音量都改成同步读写安卓标准接口，写完当场回读，
     * 所以不再需要「静默窗」；只保留「拖动中不覆盖 progress」这一条。
     */
    private fun syncLevels() {
        if (!levelDiagLogged) {
            levelDiagLogged = true
            Logx.event(
                LogTags.QUICK_PANEL,
                "亮/音量自检",
                "sdk" to android.os.Build.VERSION.SDK_INT,
                "brightness" to (brightness.raw() ?: -1),
                "brightnessReadErr" to (brightness.readError ?: "无"),
                "canWrite" to brightness.canWriteDirect(),
                "writeFailed" to brightness.writeFailed,
                "volume" to (volume.level()?.let { "${it.level}/${it.max}" } ?: "读不到"),
                "volumeCap" to volume.capability().name,
            )
        }
        // —— 亮度
        val percent = brightness.percent()
        brightnessSlider.locked = brightness.writeFailed
        if (percent == null) {
            brightnessSlider.valueText = "--"
        } else {
            brightnessSlider.valueText = if (brightness.writeFailed) "$percent% ›" else "$percent%"
            if (!brightnessSlider.isDragging) {
                brightnessSlider.progress = (percent - BrightnessControl.MIN_PERCENT).toFloat() /
                    (BrightnessControl.MAX_PERCENT - BrightnessControl.MIN_PERCENT)
            }
        }

        // —— 音量
        val lv = volume.level()
        if (lv == null) {
            volumeSlider.locked = false
            volumeSlider.valueText = "--"
            return
        }
        volumeSlider.locked = volume.writeFailed
        volumeSlider.snapSteps = lv.max + 1
        if (!volumeSlider.isDragging) volumeSlider.progress = lv.fraction
        volumeSlider.valueText = when {
            volume.writeFailed -> "${lv.level}/${lv.max} ›"
            lv.muted -> "静音"
            else -> "${lv.level}/${lv.max}"
        }
    }

    private fun lockedBrightness() {
        brightnessSlider.locked = true
    }

    /** 车控 / 自动任务动作：交给宿主走对应执行通道。 */
    private fun fireControl(id: String) {
        if (SceneQuickControls.defOf(id) == null && !QuickActions.isAction(id)) return
        // 第三百二十一轮：这里**不再先改一遍 prefs**。
        // 宿主最终都落到 `CarCtlRunner.run`：它会按当前状态取反、先乐观落盘再下发，
        // 失败再回滚。面板先 toggle 一次，等于让 `CarCtlRunner` 再取反一次 ——
        // 对没有真实状态回读的项（后备箱等）或状态键还不存在的项（车窗锁首次）
        // 会算回原值，点一下发的是「关/原状态」，表现就是按钮失效。
        // 乐观点亮由 CarCtlRunner 自己完成；走 VehicleController 的 21 项有异步回调刷新。
        onControl?.invoke(id)
        refresh(info)
    }

    // ------------------------------------------------------------------ 车图

    /** 应用当前自定义车图（没有就用默认剪影）。 */
    fun applyVehicleImage() {
        val bitmap = carImages.load(store.vehicleFile)
        stage.setBitmap(bitmap)
    }

    /** 用户刚选完图（宿主已存好），把新图换上。 */
    fun onVehicleImageChanged() {
        store.carHintSeen = true
        stage.hintSeen = true
        applyVehicleImage()
    }

    /** 恢复默认车模。 */
    fun resetVehicleImage() {
        carImages.clear()
        store.vehicleFile = ""
        stage.setBitmap(null)
    }

    // ------------------------------------------------------------------ 开合

    /**
     * 开合进度：**0 = 完全展开，1 = 完全收在屏幕上方看不见**。
     *
     * 入场、收起、上滑跟手、松手回弹全都只改这一个值，视觉（面板位移 / 面板淡出 /
     * 遮罩变透）由 [setProgress] 一处推导 —— 不然四套动画很容易跑偏。
     */
    private var progress = 1f
    private var anim: ValueAnimator? = null

    fun playOpen() {
        closed = false
        grabTaken = false
        syncLevels()
        setProgress(1f)
        runProgress(1f, 0f, OPEN_MS, OPEN_INTERPOLATOR, null)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MS)
        Logx.event(LogTags.QUICK_PANEL, "面板展开")
    }

    /** 收起（点遮罩 / 返回键 / 切页 / 设置里改配置）。 */
    fun requestClose() {
        if (closed) return
        closed = true
        handler.removeCallbacks(poll)
        val rest = (progress * CLOSE_MS).toLong().coerceIn(90L, CLOSE_MS.toLong())
        runProgress(progress, 1f, rest, CLOSE_INTERPOLATOR) { onClose?.invoke() }
        Logx.event(LogTags.QUICK_PANEL, "面板收起", "from" to progress)
    }

    val isOpen: Boolean get() = !closed

    private fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        card.translationY = -PANEL_H * progress
        card.alpha = 1f - 0.10f * progress
        // 遮罩跟着变透：拖到一半时能看见底下的桌面，才有「推走」的实感。
        (background as? ColorDrawable)?.alpha = ((1f - progress) * 255f).toInt().coerceIn(0, 255)
    }

    private fun runProgress(
        from: Float,
        to: Float,
        dur: Long,
        interp: TimeInterpolator,
        end: (() -> Unit)?,
    ) {
        stopAnim()
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = dur
            interpolator = interp
            addUpdateListener { setProgress(it.animatedValue as Float) }
            if (end != null) addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) end.invoke()
                }
            })
            start()
        }
    }

    private fun stopAnim() {
        anim?.let {
            it.removeAllUpdateListeners()
            it.cancel()
        }
        anim = null
    }

    // ------------------------------------------------------------------ 上滑收起

    /**
     * 面板是「从上往下滑出来」的，所以收起方向只能是**往上**[onSwipeUp] ——
     * 往下推回去会和入场方向打架，手感是错的。
     *
     * 判定放在 [onInterceptTouchEvent] 而不是 `dispatchTouchEvent`：
     * [LevelSliderView] 按下时会 `requestDisallowInterceptTouchEvent(true)`，
     * 拦截器就被系统直接跳过 —— 滑杆拖动**天然**不会被收面板抢走，不需要特判坐标。
     *
     * 面板内部其余控件（宫格 / 胶囊 / 车模）都是点击或长按，不会产生纵向位移，
     * 所以「上滑」在这层截是安全的。
     */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginGrab(ev)
            MotionEvent.ACTION_MOVE -> {
                grabVelocity.addMovement(ev)
                takeGrabIfNeeded(ev)
                if (grabTaken) return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 起点落在遮罩空白 / 面板里没有子控件的地方时会走到这里。
                // 继续交给 super，是为了保住「点空白关面板」那个 click。
                beginGrab(ev)
                return super.onTouchEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                grabVelocity.addMovement(ev)
                takeGrabIfNeeded(ev)
                if (grabTaken) {
                    // super 已经拿过 DOWN（按压态），这里补一记 CANCEL 复位，免得松手时误触发 click
                    cancelSuperPress(ev)
                    setProgress((grabDownY - ev.y) / PANEL_H)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (grabTaken) {
                    settleGrab(ev)
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (grabTaken) {
                    grabTaken = false
                    runProgress(progress, 0f, REBOUND_MS, OPEN_INTERPOLATOR, null)
                    return true
                }
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun beginGrab(ev: MotionEvent) {
        if (closed) return
        grabTaken = false
        grabDownX = ev.x
        grabDownY = ev.y
        grabVelocity.clear()
        grabVelocity.addMovement(ev)
    }

    private fun takeGrabIfNeeded(ev: MotionEvent) {
        if (closed || grabTaken) return
        val dy = ev.y - grabDownY
        val dx = ev.x - grabDownX
        if (dy > -GRAB_SLOP) return
        // 斜着划不算：竖向得明显压过横向
        if (-dy <= abs(dx) * 1.4f) return
        grabTaken = true
        // 手指进来时入场动画可能还在跑，立刻让它停在原地由手指接管
        stopAnim()
        Logx.event(
            LogTags.QUICK_PANEL,
            "手势：上滑收起面板（跟手）",
            "dy" to dy,
            "dx" to dx,
        )
    }

    private fun settleGrab(ev: MotionEvent) {
        grabVelocity.addMovement(ev)
        grabVelocity.computeCurrentVelocity(1000)
        val vy = grabVelocity.yVelocity // 往上甩时是负数
        val moved = -grabDownY + ev.y
        grabTaken = false
        if (moved <= -SWIPE_DIST || (vy <= -SWIPE_VELOCITY && moved <= -SWIPE_MIN)) {
            closed = true
            handler.removeCallbacks(poll)
            val rest = ((1f - progress) * CLOSE_MS).toLong().coerceIn(90L, CLOSE_MS.toLong())
            runProgress(progress, 1f, rest, CLOSE_INTERPOLATOR) { onClose?.invoke() }
            Logx.event(
                LogTags.QUICK_PANEL,
                "面板收起（上滑）",
                "moved" to moved,
                "vy" to vy,
            )
        } else {
            runProgress(progress, 0f, REBOUND_MS, OPEN_INTERPOLATOR, null)
            Logx.event(LogTags.QUICK_PANEL, "面板回弹", "moved" to moved, "vy" to vy)
        }
    }

    /** 给 super（View 自己的点击状态机）补一记 CANCEL，避免跟手拖动结束时误触发 click。 */
    private fun cancelSuperPress(ev: MotionEvent) {
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.onTouchEvent(cancel)
        cancel.recycle()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(poll)
        stopAnim()
        grabVelocity.recycle()
        // 2.0.45：退订系统设置变化，否则 ContentResolver 上会一直挂着这个观察者
        volume.unwatch()
    }

    /**
     * 挂上时就订阅「别处改了音量 / 亮度」（2.0.45）。
     *
     * 之前只有 700ms 轮询：方向盘按一下音量，面板最多晚 0.7 秒才跟上。
     * 现在推送与轮询并行 —— 推送先到就立刻刷，推送没注册上（老 ROM）轮询继续兜底，
     * 两条路各自都能独立工作，不存在「推到就丢轮询」的耦合。
     */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        volume.watch { if (!closed) syncLevels() }
    }

    companion object {
        /**
         * 面板高（1080 坐标）。
         *
         * 设计稿 600 是画在 720 上的，等比 ×1.5 = 900。但实测量出来：这台车机的
         * Dock 顶边就在 **900**（Dock 132 + 底部边距 48），面板取 900 会**贴着** Dock，
         * 没有设计稿里「露一条桌面」的呼吸感。所以压到 876，留 24 的间隙。
         */
        const val PANEL_H = 876f

        /** 底部圆角（设计稿 28 × 1.5 ≈ 42，这里取 36 更贴近项目卡片档位）。 */
        private const val CORNER = 36f

        /** 面板可见时的状态轮询间隔（与音量广播互补：亮度靠这个跟上）。 */
        private const val POLL_MS = 700L

        /** 展开动画时长 / 收起基准时长 / 松手回弹时长。 */
        private const val OPEN_MS = 280L
        private const val CLOSE_MS = 220L
        private const val REBOUND_MS = 200L

        /** 上滑起手判定：竖向超过这个位移、且比横向明显更竖，才认为「是在把面板推上去」。 */
        private const val GRAB_SLOP = 24f

        /** 松手结算：拖过这个距离就收（约面板高的 18%）。 */
        private const val SWIPE_DIST = 160f

        /** 快速甩动时位移可以小一点（px/s），但至少要离开原位这么多，避免误触。 */
        private const val SWIPE_VELOCITY = 900f
        private const val SWIPE_MIN = 48f

        private val OPEN_INTERPOLATOR: TimeInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        private val CLOSE_INTERPOLATOR: TimeInterpolator = PathInterpolator(0.4f, 0f, 1f, 1f)
    }
}

// ======================================================================
// 自绘小控件
// ======================================================================

/**
 * 「可按的卡片」基类（2.0.45）：按压变淡 + 短按回调 + **长按回调**。
 *
 * 三个自绘卡（宫格 / 胶囊）原本各自写了一份 `onTouchEvent`，只认 DOWN/UP ——
 * 于是 `setOnLongClickListener` 永远不会触发（View 的 long click 是在
 * `onTouchEvent` 里自己起延时任务的，被这些手写实现绕过了）。
 * 编辑态要靠长按进，所以把这套逻辑提到基类，三处共用：
 *
 * - 按下 520ms 不动 → [performLongClick]（由外部 `setOnLongClickListener` 接）；
 * - 手指移开 24px 就取消长按（避免「想滑一下结果弹了编辑器」）；
 * - 长按已经触发过的，松手**不再**当成点击（不然会「进了编辑器还顺手执行了车控」）。
 */
private abstract class PressCardView(context: Context) : View(context) {

    /** 短按回调（长按走标准 `setOnLongClickListener`）。 */
    var onClick: (() -> Unit)? = null

    private var longFired = false
    private var downX = 0f
    private var downY = 0f
    private val longTask = Runnable {
        longFired = true
        alpha = 1f
        performLongClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                alpha = 0.7f
                longFired = false
                downX = event.x
                downY = event.y
                removeCallbacks(longTask)
                postDelayed(longTask, LONG_PRESS_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.x - downX) + kotlin.math.abs(event.y - downY) > 24f) {
                    removeCallbacks(longTask)
                    alpha = 1f
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longTask)
                alpha = 1f
                val inside = event.x in 0f..width.toFloat() && event.y in 0f..height.toFloat()
                if (!longFired && inside) onClick?.invoke()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longTask)
                alpha = 1f
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(longTask)
    }

    companion object {
        /** 长按判定时长：比系统默认 500ms 稍长，避开「手抖按住」的误触。 */
        private const val LONG_PRESS_MS = 520L
    }
}

/** 宫格卡：图标 + 名称 + 状态。 */
private class QuickTileView(context: Context, private val pal: Palette) : PressCardView(context) {

    var controlId: String? = null
        private set
    var status: String = ""
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var label = ""
    private var glyph = com.cardesk.launcher.core.CtlGlyph.POWER
    private var on = false
    private var empty = false

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.6f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
    }

    fun setControl(id: String, label: String, glyph: com.cardesk.launcher.core.CtlGlyph) {
        controlId = id
        this.label = label
        this.glyph = glyph
        invalidate()
    }

    fun setEmpty() {
        empty = true
        invalidate()
    }

    fun setOn(on: Boolean) {
        if (this.on == on) return
        this.on = on
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val active = on
        // 2.0.42：点亮态从「右上角一个小圆点」改成**整卡 accentSoft 底**——
        // 圆点那个写法在白天主题下几乎看不出来，而且和胶囊的选中态不是一套语言。
        fill.color = if (active) pal.accentSoft else pal.surface
        canvas.drawRoundRect(RectF(0f, 0f, w, h), Shape.CARD, Shape.CARD, fill)
        if (empty) {
            // 空位：一个淡「＋」—— 比一个圆点更说明「这里可以放东西」
            iconPaint.color = pal.textFaint
            iconPaint.strokeWidth = 2.4f
            val cx = w / 2f
            val cy = h / 2f
            canvas.drawLine(cx - 12f, cy, cx + 12f, cy, iconPaint)
            canvas.drawLine(cx, cy - 12f, cx, cy + 12f, iconPaint)
            return
        }

        // 图标区 / 标签 / 状态三段，互不侵占：
        // 图标 56（占 24…80）、标签基线 0.68h（≈98）、状态基线 0.875h（≈126）。
        // 旧版图标放在 0.36h、尺寸 44，热浪会压到标签上，24px 的标签又被 123 高的卡压扁。
        iconPaint.strokeWidth = 3.2f
        iconPaint.color = if (active) pal.accent else pal.textDim
        CarIcons.draw(canvas, glyph, w / 2f, h * 0.37f, 56f, iconPaint)

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textPaint.textSize = 24f
        textPaint.color = if (active) pal.accent else pal.text
        canvas.drawText(label, w / 2f, h * 0.68f, textPaint)

        textPaint.textSize = 19f
        textPaint.color = if (active) pal.accent else pal.textFaint
        canvas.drawText(status, w / 2f, h * 0.875f, textPaint)
    }

}

/** 信息格：标题 + 数值 + 单位。 */
private class QuickInfoView(context: Context, private val pal: Palette) : View(context) {

    private var label = ""
    private var unit = ""
    private var value = "--"
    private var empty = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        // 2.0.45：要能长按进编辑态 ⇒ 必须可点。
        // 不可点的 View 不会消费 DOWN，长按监听也就永远等不到事件。
        isClickable = true
    }

    fun setSpec(label: String, unit: String) {
        this.label = label
        this.unit = unit
        invalidate()
    }

    fun setEmpty() {
        empty = true
        invalidate()
    }

    fun setValue(value: String, unit: String) {
        this.value = value
        if (unit.isNotEmpty()) this.unit = unit
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (empty) return
        fill.color = pal.surface
        canvas.drawRoundRect(RectF(0f, 0f, w, h), Shape.INNER, Shape.INNER, fill)

        paint.textAlign = Paint.Align.LEFT
        paint.typeface = Typeface.DEFAULT
        paint.textSize = 22f
        paint.color = pal.textDim
        canvas.drawText(label, 22f, h * 0.36f, paint)

        valuePaint.textAlign = Paint.Align.LEFT
        valuePaint.textSize = 44f
        valuePaint.color = pal.text
        canvas.drawText(value, 22f, h * 0.84f, valuePaint)

        if (unit.isNotEmpty()) {
            val valueWidth = valuePaint.measureText(value)
            paint.textSize = 20f
            paint.color = pal.textFaint
            canvas.drawText(unit, 22f + valueWidth + 6f, h * 0.84f, paint)
        }
    }
}

/** 快捷胶囊：图标 + 文案。 */
private class QuickPillView(context: Context, private val pal: Palette) : PressCardView(context) {

    companion object {
        /** 文字起点（图标右侧留白之后的 x），与 [onDraw] 里的图标位置配套。 */
        private const val TEXT_LEFT = 44f
    }

    var controlId: String? = null
        private set
    private var label = ""
    private var glyph = com.cardesk.launcher.core.CtlGlyph.POWER
    private var on = false

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.4f
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
    }

    fun setControl(id: String, label: String, glyph: com.cardesk.launcher.core.CtlGlyph) {
        controlId = id
        this.label = label
        this.glyph = glyph
        invalidate()
    }

    fun setOn(on: Boolean) {
        if (this.on == on) return
        this.on = on
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val active = on
        fill.color = if (active) pal.accentSoft else pal.surface
        canvas.drawRoundRect(RectF(0f, 0f, w, h), Shape.INNER, Shape.INNER, fill)

        // 2.0.42：图标 26、描边 2.8（与宫格同一套细线语法），文字左移一点给图标让位
        iconPaint.strokeWidth = 2.8f
        iconPaint.color = if (active) pal.accent else pal.textDim
        CarIcons.draw(canvas, glyph, 26f, h / 2f, 26f, iconPaint)

        paint.textSize = 20f
        paint.textAlign = Paint.Align.LEFT
        paint.color = if (active) pal.accent else pal.text
        paint.typeface = Typeface.DEFAULT
        // 放不下就截断加省略号：宁可「后视镜加…」也不要画出胶囊外
        val avail = w - TEXT_LEFT - 10f
        val text = ellipsize(paint, label, avail)
        canvas.drawText(text, TEXT_LEFT, h / 2f + 7f, paint)
    }

    /** 按可用宽度截断（`Paint` 手动绘制没有 ellipsize 参数，只能自己量）。 */
    private fun ellipsize(p: Paint, text: String, avail: Float): String {
        if (p.measureText(text) <= avail) return text
        var cut = text
        while (cut.length > 1 && p.measureText("$cut…") > avail) cut = cut.substring(0, cut.length - 1)
        return "$cut…"
    }

}

/**
 * 车模卡：默认画 C11 正前视剪影，用户换过图就直接铺 bitmap 等比居中。
 *
 * 长按（500ms）→ 换图；短按也进同一个入口（长按不该是唯一通路，车机上按住不放不自然）。
 * 右下角那枚「长按更换图片」提示在用户换过一次后不再画。
 */
private class CarStageView(context: Context, private val pal: Palette) : View(context) {

    var onLongPress: (() -> Unit)? = null
    var onClick: (() -> Unit)? = null

    var hintSeen = false
        set(value) { field = value; invalidate() }

    private var bitmap: Bitmap? = null

    private val bodyFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lampFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wheelFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPath = Path()

    private var downAt = 0L
    private var pressRunnable: Runnable? = null

    init {
        isClickable = true
    }

    fun setBitmap(bmp: Bitmap?) {
        bitmap = bmp
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()

        // 卡底
        bodyFill.color = pal.surface
        canvas.drawRoundRect(RectF(0f, 0f, w, h), Shape.CARD, Shape.CARD, bodyFill)

        // 底部光斑（设计稿的 glow）
        glowPaint.shader = android.graphics.RadialGradient(
            w / 2f, h * 1.05f, h * 0.62f,
            intArrayOf(pal.accentSoft, 0x00000000),
            null, android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, h * 0.55f, w, h, glowPaint)
        glowPaint.shader = null

        val bmp = bitmap
        if (bmp != null) {
            // 等比居中，最长边吃到 78%
            val maxW = w * 0.78f
            val maxH = h * 0.78f
            val scale = minOf(maxW / bmp.width, maxH / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val dst = RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            drawDefaultCar(canvas, w, h)
        }

        if (!hintSeen) {
            hintPaint.textSize = 20f
            hintPaint.textAlign = Paint.Align.RIGHT
            hintPaint.color = pal.textFaint
            canvas.drawText("长按更换图片", w - 26f, h - 22f, hintPaint)
        }
    }

    /** 默认车模：C11 正前视剪影（车身 + 风挡 + 灯 + 双轮）。 */
    private fun drawDefaultCar(canvas: Canvas, w: Float, h: Float) {
        val cx = w / 2f
        val baseY = h * 0.72f
        // 整体取卡宽的 0.72 当车宽 —— 铺满 900 会显得扁，留白才像「摆放模型」
        val u = w * 0.0016f * 0.72f

        bodyFill.color = pal.carBody
        bodyPath.reset()
        // 车身：硬朗剪影（车顶用直线不用曲线 —— 曲线会拱成「面包」，看着像脸）
        bodyPath.moveTo(cx - 190 * u * 1.2f, baseY)
        bodyPath.lineTo(cx - 200 * u * 1.2f, baseY - 46 * u * 1.2f)
        bodyPath.lineTo(cx - 168 * u * 1.2f, baseY - 82 * u * 1.2f)
        bodyPath.lineTo(cx - 84 * u * 1.2f, baseY - 122 * u * 1.2f)
        bodyPath.lineTo(cx + 84 * u * 1.2f, baseY - 122 * u * 1.2f)
        bodyPath.lineTo(cx + 168 * u * 1.2f, baseY - 82 * u * 1.2f)
        bodyPath.lineTo(cx + 200 * u * 1.2f, baseY - 46 * u * 1.2f)
        bodyPath.lineTo(cx + 190 * u * 1.2f, baseY)
        bodyPath.close()
        canvas.drawPath(bodyPath, bodyFill)

        // 风挡：梯形，压在车顶下方
        glassFill.color = 0x66000000 or (pal.carBody and 0x00FFFFFF)
        bodyPath.reset()
        bodyPath.moveTo(cx - 76 * u * 1.2f, baseY - 118 * u * 1.2f)
        bodyPath.lineTo(cx - 52 * u * 1.2f, baseY - 94 * u * 1.2f)
        bodyPath.lineTo(cx + 52 * u * 1.2f, baseY - 94 * u * 1.2f)
        bodyPath.lineTo(cx + 76 * u * 1.2f, baseY - 118 * u * 1.2f)
        bodyPath.close()
        canvas.drawPath(bodyPath, glassFill)

        // 大灯：贴车头外侧、扁，别挤到中间变成「眼睛」
        lampFill.color = 0xCCFFFFFF.toInt()
        canvas.drawRoundRect(
            RectF(cx - 186 * u * 1.2f, baseY - 76 * u * 1.2f, cx - 132 * u * 1.2f, baseY - 64 * u * 1.2f),
            6f, 6f, lampFill,
        )
        canvas.drawRoundRect(
            RectF(cx + 132 * u * 1.2f, baseY - 76 * u * 1.2f, cx + 186 * u * 1.2f, baseY - 64 * u * 1.2f),
            6f, 6f, lampFill,
        )

        // 格栅：宽、矮、低
        wheelFill.color = 0x33000000
        canvas.drawRoundRect(
            RectF(cx - 76 * u * 1.2f, baseY - 58 * u * 1.2f, cx + 76 * u * 1.2f, baseY - 24 * u * 1.2f),
            10f, 10f, wheelFill,
        )

        // 下进气：一条细横线，把「车脸」拉宽
        wheelFill.color = 0x22000000
        canvas.drawRoundRect(
            RectF(cx - 128 * u * 1.2f, baseY - 12 * u * 1.2f, cx + 128 * u * 1.2f, baseY - 2 * u * 1.2f),
            4f, 4f, wheelFill,
        )

        // 双轮
        wheelFill.color = 0xCC101820.toInt()
        canvas.drawRoundRect(
            RectF(cx - 206 * u * 1.2f, baseY - 26 * u * 1.2f, cx - 168 * u * 1.2f, baseY + 14 * u * 1.2f),
            12f, 12f, wheelFill,
        )
        canvas.drawRoundRect(
            RectF(cx + 168 * u * 1.2f, baseY - 26 * u * 1.2f, cx + 206 * u * 1.2f, baseY + 14 * u * 1.2f),
            12f, 12f, wheelFill,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = System.currentTimeMillis()
                alpha = 0.92f
                pressRunnable = Runnable {
                    alpha = 1f
                    onLongPress?.invoke()
                }.also { postDelayed(it, 500) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // 位移超过 12px 视为滚动/拖动，取消长按
                if (abs(event.x - width / 2f) > width / 2f + 40f) cancelPress()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val wasPress = pressRunnable != null
                cancelPress()
                alpha = 1f
                // 短按（松手时长按还没触发）也进换图
                if (wasPress && System.currentTimeMillis() - downAt < 500) onClick?.invoke()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                alpha = 1f
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelPress() {
        pressRunnable?.let { removeCallbacks(it) }
        pressRunnable = null
    }
}

/** 驾驶模式条左侧的小车图标。 */
private class ModeIconView(context: Context, private val pal: Palette) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.6f
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = pal.accent
        CarIcons.draw(canvas, com.cardesk.launcher.core.CtlGlyph.WHEEL, width / 2f, height / 2f, width * 0.8f, paint)
    }
}

/**
 * 车控 id → 图标字形（2.0.45 从 [QuickPanelView] 里提出来）。
 *
 * 26 项目自带 `glyph`，其余按**分类兜底**，保证每张卡都有东西画。
 * 编辑器和面板本体读同一份，不然同一个「一键关窗」在两处会长得不一样 ——
 * 那种不一致比没有图标更让人迷惑。
 */
internal fun panelGlyphFor(id: String): com.cardesk.launcher.core.CtlGlyph {
    QuickActions.defOf(id)?.glyph?.let { return it }
    SceneQuickControls.defOf(id)?.glyph?.let { return it }
    return when (SceneQuickControls.defOf(id)?.category) {
        SceneQuickControls.Category.SEAT -> com.cardesk.launcher.core.CtlGlyph.SEAT_HEAT
        SceneQuickControls.Category.HVAC -> com.cardesk.launcher.core.CtlGlyph.LOOP
        SceneQuickControls.Category.BODY -> com.cardesk.launcher.core.CtlGlyph.WINDOW_LOCK
        SceneQuickControls.Category.LIGHT -> com.cardesk.launcher.core.CtlGlyph.AUTO
        SceneQuickControls.Category.DRIVE -> com.cardesk.launcher.core.CtlGlyph.WHEEL
        SceneQuickControls.Category.CABIN -> com.cardesk.launcher.core.CtlGlyph.PERSON
        SceneQuickControls.Category.SCENE -> com.cardesk.launcher.core.CtlGlyph.MOON
        SceneQuickControls.Category.OTHER -> com.cardesk.launcher.core.CtlGlyph.SHIELD
        null -> com.cardesk.launcher.core.CtlGlyph.POWER
    }
}
