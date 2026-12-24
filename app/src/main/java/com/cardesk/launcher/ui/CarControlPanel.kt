package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.widget.LinearLayout
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.leap.LeapActuator
import com.cardesk.launcher.vehicle.leap.LeapIo
import com.cardesk.launcher.vehicle.leap.LeapSpec
import kotlin.math.cos
import kotlin.math.sin

/**
 * 设置 → 车控 →「车控快捷键」的按键面板（2.0.19）。
 *
 * ## 为什么单独做一个面板
 *
 * 车控能力（空调 / 座椅 / 灯光 / 驾驶模式 / 场景 / 童锁 / 氛围灯）其实
 * 早就在 [LeapActuator] 里齐了 —— 但设置页里**没有入口**，用户只能进
 * 桌面空调浮层那一小片，看不到灯、模式、场景这些。这里把《C11 车机控制
 * 接口文档》（`Mariobolo/c11assistant`）里列出的开关**一次性摆全**。
 *
 * ## 状态从哪来
 *
 * 这些广播下发后**车机不回执**，所以「现在开没开」只能记我们自己发过的值
 * （[Prefs.ctlBool] / [Prefs.ctlInt]）。写入失败会回滚，界面不会假装成功。
 * 真车状态仍以仪表为准 —— 这一页是「遥控器」，不是仪表。
 *
 * ## 图标
 *
 * 全部按桌面风格**自绘矢量**（[CarIcons]）：2.2px 圆头描边、无位图、
 * 日夜两套配色都读 [Palette]，不做资源图。
 */
class CarControlPanel(
    context: Context,
    private val pal: Palette,
    private val prefs: Prefs,
    /** 设置页的字号档（1.0 / 1.15 / 1.3 / 1.6…），按键高度和文字跟着走。 */
    private val scale: Float = 1f,
) : LinearLayout(context) {

    /** 结果提示（由设置页接到它的 toast）。 */
    var onNotify: ((String) -> Unit)? = null

    private enum class Kind { TOGGLE, MOMENT, RADIO, LEVEL }

    private data class Item(
        val id: String,
        val label: String,
        val glyph: CarControlPanelGlyph,
        val kind: Kind,
        val group: String = "",
    )

    private val groups: List<Pair<String, List<Item>>> = listOf(
        "空调" to listOf(
            Item("ac_power", "空调电源", CarControlPanelGlyph.POWER, Kind.TOGGLE),
            Item("ac_max", "最大制冷", CarControlPanelGlyph.SNOW, Kind.TOGGLE),
            Item("ac_inner", "内循环", CarControlPanelGlyph.RECIRC, Kind.TOGGLE),
            Item("ac_fan_down", "风量 −", CarControlPanelGlyph.FAN_DOWN, Kind.MOMENT),
            Item("ac_fan_up", "风量 ＋", CarControlPanelGlyph.FAN_UP, Kind.MOMENT),
            Item("ac_panel", "空调面板", CarControlPanelGlyph.PANEL, Kind.MOMENT),
        ),
        "座椅（点一次开，再点一次关）" to listOf(
            Item("seat_dh", "主驾加热", CarControlPanelGlyph.SEAT_HEAT, Kind.LEVEL),
            Item("seat_dv", "主驾通风", CarControlPanelGlyph.SEAT_VENT, Kind.LEVEL),
            Item("seat_ph", "副驾加热", CarControlPanelGlyph.SEAT_HEAT, Kind.LEVEL),
            Item("seat_pv", "副驾通风", CarControlPanelGlyph.SEAT_VENT, Kind.LEVEL),
        ),
        "灯光" to listOf(
            Item("light_low", "近光", CarControlPanelGlyph.LAMP_LOW, Kind.TOGGLE),
            Item("light_high", "远光", CarControlPanelGlyph.LAMP_HIGH, Kind.TOGGLE),
            Item("light_fogf", "前雾灯", CarControlPanelGlyph.FOG_F, Kind.TOGGLE),
            Item("light_fogr", "后雾灯", CarControlPanelGlyph.FOG_R, Kind.TOGGLE),
            Item("light_pos", "示廓灯", CarControlPanelGlyph.POS, Kind.TOGGLE),
            Item("light_auto", "自动大灯", CarControlPanelGlyph.AUTO, Kind.MOMENT),
            Item("light_off", "全关", CarControlPanelGlyph.OFF, Kind.MOMENT),
        ),
        "驾驶模式" to listOf(
            Item("mode_comfort", "舒适", CarControlPanelGlyph.WHEEL, Kind.RADIO, "drive"),
            Item("mode_sport", "运动", CarControlPanelGlyph.WHEEL, Kind.RADIO, "drive"),
            Item("mode_custom", "自定义", CarControlPanelGlyph.WHEEL, Kind.RADIO, "drive"),
            Item("mode_extreme", "极致", CarControlPanelGlyph.WHEEL, Kind.RADIO, "drive"),
            Item("mode_eco", "经济", CarControlPanelGlyph.WHEEL, Kind.RADIO, "drive"),
        ),
        "场景模式" to listOf(
            Item("scn_guard", "守护", CarControlPanelGlyph.SHIELD, Kind.TOGGLE),
            Item("scn_rest", "小憩", CarControlPanelGlyph.MOON, Kind.TOGGLE),
            Item("scn_exp", "体验", CarControlPanelGlyph.EYE, Kind.TOGGLE),
            Item("scn_camp", "露营", CarControlPanelGlyph.TENT, Kind.TOGGLE),
            Item("scn_save", "省电", CarControlPanelGlyph.BATTERY, Kind.TOGGLE),
            Item("scn_sentinel", "哨兵", CarControlPanelGlyph.LEAF, Kind.TOGGLE),
        ),
        "其他" to listOf(
            Item("child_lock", "童锁", CarControlPanelGlyph.LOCK, Kind.TOGGLE),
            Item("ambient", "氛围灯", CarControlPanelGlyph.GLOW, Kind.TOGGLE),
            Item("pedestrian", "行人警示", CarControlPanelGlyph.PERSON, Kind.TOGGLE),
            Item("back_home", "回桌面", CarControlPanelGlyph.HOME, Kind.MOMENT),
        ),
    )

    private val tiles = LinkedHashMap<String, Tile>()
    private val columns = 6

    init {
        orientation = VERTICAL
        var isFirst = true
        groups.forEach { (title, items) ->
            val head = uiText(title, 16f * scale, pal.textDim, bold = true)
            addView(head, LayoutParams(-1, -2).also { if (!isFirst) it.topMargin = (18 * scale).toInt() })
            isFirst = false

            var i = 0
            while (i < items.size) {
                val row = LinearLayout(context).apply { orientation = HORIZONTAL }
                addView(row, LayoutParams(-1, -2).also { it.topMargin = (10 * scale).toInt() })
                for (col in 0 until columns) {
                    val item = items.getOrNull(i + col)
                    if (item == null) {
                        row.addView(View(context), LayoutParams(0, 1, 1f).also { lp -> if (col > 0) lp.leftMargin = 10 })
                        continue
                    }
                    val tile = Tile(item)
                    tiles[item.id] = tile
                    row.addView(
                        tile,
                        LayoutParams(0, (96 * scale).toInt(), 1f).also { lp -> if (col > 0) lp.leftMargin = 10 },
                    )
                }
                i += columns
            }
        }
        refreshAll()
    }

    // ------------------------------------------------------------------ 状态

    private fun uiText(s: String, px: Float, color: Int, bold: Boolean = false): android.widget.TextView =
        Ui.text(context, s, px, color, bold)

    private fun isActive(item: Item): Boolean = when (item.kind) {
        Kind.TOGGLE -> prefs.ctlBool(item.id)
        Kind.LEVEL -> prefs.ctlInt(item.id, 0) > 0
        Kind.RADIO -> prefs.ctlString("${item.group}_radio", "") == item.id
        Kind.MOMENT -> false
    }

    fun refreshAll() {
        tiles.values.forEach { it.invalidate() }
    }

    // ------------------------------------------------------------------ 点击

    private fun activate(item: Item) {
        when (item.kind) {
            Kind.MOMENT -> {
                Thread {
                    val ok = execute(item, true)
                    post { notify(item, ok, "") }
                }.start()
            }

            Kind.RADIO -> {
                // 单选：先落盘选中项（界面立刻反馈），再下发
                prefs.setCtlString("${item.group}_radio", item.id)
                refreshAll()
                Thread {
                    val ok = execute(item, true)
                    post { notify(item, ok, "") }
                }.start()
            }

            Kind.TOGGLE -> {
                val next = !prefs.ctlBool(item.id)
                prefs.setCtlBool(item.id, next) // 乐观更新
                refreshAll()
                Thread {
                    val ok = execute(item, next)
                    post {
                        if (!ok) {
                            prefs.setCtlBool(item.id, !next) // 回滚
                            refreshAll()
                        }
                        notify(item, ok, if (next) "开" else "关")
                    }
                }.start()
            }

            Kind.LEVEL -> {
                val next = (prefs.ctlInt(item.id, 0) + 1) % 4
                prefs.setCtlInt(item.id, next)
                refreshAll()
                Thread {
                    val ok = execute(item, next > 0)
                    post {
                        if (!ok) {
                            prefs.setCtlInt(item.id, 0)
                            refreshAll()
                        }
                        // 第三百五十五轮：档位回到三档，文案跟着说「N 档」
                        notify(item, ok, if (next == 0) "关" else "$next 档")
                    }
                }.start()
            }
        }
    }

    private fun notify(item: Item, ok: Boolean, suffix: String) {
        val text = if (ok) {
            "「${item.label}」${suffix.ifEmpty { "已执行" }}"
        } else {
            "「${item.label}」没有生效（通道 ${LeapIo.statusLine()}）"
        }
        Logx.event(
            LogTags.HVAC, "车控快捷键",
            "id" to item.id, "ok" to ok, "arg" to suffix, "io" to LeapIo.statusLine(),
        )
        onNotify?.invoke(text)
    }

    /**
     * 真正下发。**在后台线程执行**（`settings put` 兜底时可能占住 shell 几百毫秒）。
     *
     * 注意 [Item.kind] 为 LEVEL 时 [on] 只表示「是否为 0 档」，
     * 具体档位已经在 [Prefs] 里落过盘，这里读它。
     */
    private fun execute(item: Item, on: Boolean): Boolean {
        fun fan(delta: Int): Boolean {
            val v = (prefs.ctlInt("fan", 3) + delta).coerceIn(0, 7)
            val ok = LeapActuator.setFan(v)
            if (ok) prefs.setCtlInt("fan", v)
            return ok
        }

        fun seat(driver: Boolean, heat: Boolean): Boolean =
            LeapActuator.setSeat(driver, heat, prefs.ctlInt(item.id, 0).coerceIn(0, 3))

        return try {
            when (item.id) {
            "ac_power" -> LeapActuator.acPower(on)
            "ac_max" -> LeapActuator.acMax(on)
            "ac_inner" -> LeapActuator.setInnerLoop(on)
            "ac_fan_down" -> fan(-1)
            "ac_fan_up" -> fan(+1)
            "ac_panel" -> LeapActuator.openAcPage()

            "seat_dh" -> seat(driver = true, heat = true)
            "seat_dv" -> seat(driver = true, heat = false)
            "seat_ph" -> seat(driver = false, heat = true)
            "seat_pv" -> seat(driver = false, heat = false)

            "light_low" -> LeapActuator.light(LeapSpec.EXTRA_LOW_BEAM, on)
            "light_high" -> LeapActuator.light(LeapSpec.EXTRA_HIGH_BEAM, on)
            "light_fogf" -> LeapActuator.light(LeapSpec.EXTRA_FRONT_FOG, on)
            "light_fogr" -> LeapActuator.light(LeapSpec.EXTRA_REAR_FOG, on)
            "light_pos" -> LeapActuator.light(LeapSpec.EXTRA_POSITION_LIGHT, on)
            "light_auto" -> LeapActuator.light(LeapSpec.EXTRA_AUTO_LIGHT, true)
            "light_off" -> LeapActuator.light(LeapSpec.EXTRA_ALL_LIGHT_OFF, true)

            "mode_comfort" -> LeapActuator.driverMode(LeapSpec.MODE_COMFORT)
            "mode_sport" -> LeapActuator.driverMode(LeapSpec.MODE_SPORT)
            "mode_custom" -> LeapActuator.driverMode(LeapSpec.MODE_CUSTOM)
            "mode_extreme" -> LeapActuator.driverMode(LeapSpec.MODE_EXTREME)
            "mode_eco" -> LeapActuator.driverMode(LeapSpec.MODE_ECO)

            "scn_guard" -> LeapActuator.scene(LeapSpec.EXTRA_GUARD, on)
            "scn_rest" -> LeapActuator.scene(LeapSpec.EXTRA_REST, on)
            "scn_exp" -> LeapActuator.scene(LeapSpec.EXTRA_EXPERIENCE, on)
            "scn_camp" -> LeapActuator.scene(LeapSpec.EXTRA_CAMPING, on)
            "scn_save" -> LeapActuator.scene(LeapSpec.EXTRA_POWER_SAVE, on)
            "scn_sentinel" -> LeapActuator.scene(LeapSpec.EXTRA_SENTINEL, on)

            "child_lock" -> LeapActuator.childLock(on)
            "ambient" -> LeapActuator.setAmbient(on)
            "pedestrian" -> LeapActuator.light(LeapSpec.EXTRA_PEDESTRIAN, on)
            "back_home" -> LeapIo.broadcastRaw(LeapSpec.ACT_BACK_HOME)
            else -> false
            }
        } catch (e: Throwable) {
            Logx.w(LogTags.HVAC, "车控快捷键执行异常", e, "id" to item.id)
            false
        }
    }

    // ------------------------------------------------------------------ 单键

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val box = RectF()

    private inner class Tile(val item: Item) : View(context) {

        init {
            isClickable = true
            isFocusable = true
            contentDescription = item.label
            setOnClickListener {
                Logx.event(LogTags.HVAC, "车控快捷键点击", "id" to item.id, "label" to item.label)
                activate(item)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val active = isActive(item)
            box.set(0f, 0f, w, h)

            bgPaint.color = if (active) mix(pal.accent, pal.surface, 0.18f) else pal.surfaceSoft
            canvas.drawRoundRect(box, 14f, 14f, bgPaint)
            if (active) {
                ringPaint.color = mix(pal.accent, pal.surface, 0.55f)
                box.inset(0.7f, 0.7f)
                canvas.drawRoundRect(box, 14f, 14f, ringPaint)
                box.set(0f, 0f, w, h)
            }

            val ink = if (active) pal.accent else pal.text
            iconPaint.color = ink
            // 图标直径：窄格子按高度算、宽格子按宽度的 1/3 算，避免 190×96 那种扁格里图标过小
            val iconSize = minOf(w * 0.34f, h * 0.42f)
            CarIcons.draw(canvas, item.glyph, w / 2f, h * 0.36f, iconSize, iconPaint)

            labelPaint.color = if (active) pal.accent else pal.textDim
            labelPaint.textSize = 15f * scale
            labelPaint.typeface = android.graphics.Typeface.DEFAULT
            canvas.drawText(item.label, w / 2f, h - 10f * scale, labelPaint)

            // 座椅状态点：亮一个点 = 已开（这条通道只有开/关，没有 1/2/3 档）
            if (item.kind == Kind.LEVEL) {
                val lv = prefs.ctlInt(item.id, 0)
                dotPaint.color = if (active) pal.accent else pal.textFaint
                for (k in 0 until 3) {
                    val cx = w / 2f + (k - 1) * 11f * scale
                    canvas.drawCircle(cx, h - 24f * scale, if (k < lv) 3.2f else 1.8f, dotPaint)
                }
            }
        }
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val ta = 1f - t
        val aa = ((a ushr 24) and 0xFF) * ta + ((b ushr 24) and 0xFF) * t
        val rr = ((a ushr 16) and 0xFF) * ta + ((b ushr 16) and 0xFF) * t
        val gg = ((a ushr 8) and 0xFF) * ta + ((b ushr 8) and 0xFF) * t
        val bb = (a and 0xFF) * ta + (b and 0xFF) * t
        return ((aa.toInt() and 0xFF) shl 24) or ((rr.toInt() and 0xFF) shl 16) or
            ((gg.toInt() and 0xFF) shl 8) or (bb.toInt() and 0xFF)
    }
}

/**
 * 车控快捷键的**自绘矢量图标**（2.0.19）。
 *
 * 全部按 2.2px 圆头描边的线条画，跟桌面 Dock / 空调浮层那套一致：
 * 不用 drawable、不用 emoji（车机上 emoji 字体不一定有，渲染会变成豆腐块）。
 *
 * 坐标系：以 (cx, cy) 为中心、`size` 为直径的方框，内部按 -1..1 归一化。
 */
internal object CarIcons {

    // ———————————————— 素材矢量化填充（对齐车友版，2026-12-14） ————————————————
    //
    // 车友版把 13 个车控点改成**素材外轮廓填充**（见 [CtlGlyphPaths]），
    // 我们用同一份点集、同一套口径接进来，只保留我们自己的枚举名做映射：
    //
    // 1. 填充而不是描边 —— 笔画粗细就是素材本身的粗细，不靠 strokeWidth 模拟；
    // 2. `EVEN_ODD` —— 轮廓里带孔（灯罩内腔、示廓灯的椭圆）才会被正确挖空；
    // 3. Path 只建一次（单位空间 y∈[-1,1]），绘制时用 canvas 变换缩放。
    //
    // 没进这张表的（电源 / 雪花 / 风扇 / 后视镜两枚 / 场景类）继续走下面的描边分支。

    /** 素材轮廓填充字形的视觉缩放（见 [fillGlyph]）。 */
    private const val FILL_SIZE_SCALE = 0.72f

    /** 填充画笔：与线稿分支共用调用方给的颜色，只切到 FILL。 */
    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** 单位空间轮廓（y∈[-1,1]）。首次用到时构建，之后复用。 */
    private val glyphPaths: Map<CarControlPanelGlyph, Path> by lazy {
        fun build(counts: ShortArray, coords: ShortArray): Path {
            val path = Path()
            path.fillType = Path.FillType.EVEN_ODD
            var ci = 0
            for (cnt in counts) {
                for (k in 0 until cnt) {
                    val px = coords[ci] / CtlGlyphPaths.K
                    val py = coords[ci + 1] / CtlGlyphPaths.K
                    ci += 2
                    if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
            }
            return path
        }
        mapOf(
            CarControlPanelGlyph.SEAT_HEAT to build(CtlGlyphPaths.SEAT_HEAT_N, CtlGlyphPaths.SEAT_HEAT_P),
            CarControlPanelGlyph.SEAT_VENT to build(CtlGlyphPaths.SEAT_VENT_N, CtlGlyphPaths.SEAT_VENT_P),
            CarControlPanelGlyph.DEFROST_FRONT to build(CtlGlyphPaths.DEFROST_F_N, CtlGlyphPaths.DEFROST_F_P),
            CarControlPanelGlyph.DEFROST_REAR to build(CtlGlyphPaths.DEFROST_R_N, CtlGlyphPaths.DEFROST_R_P),
            CarControlPanelGlyph.LAMP_LOW to build(CtlGlyphPaths.LAMP_LOW_N, CtlGlyphPaths.LAMP_LOW_P),
            CarControlPanelGlyph.LAMP_HIGH to build(CtlGlyphPaths.LAMP_HIGH_N, CtlGlyphPaths.LAMP_HIGH_P),
            CarControlPanelGlyph.FOG_F to build(CtlGlyphPaths.FOG_F_N, CtlGlyphPaths.FOG_F_P),
            CarControlPanelGlyph.FOG_R to build(CtlGlyphPaths.FOG_R_N, CtlGlyphPaths.FOG_R_P),
            CarControlPanelGlyph.POS to build(CtlGlyphPaths.POS_N, CtlGlyphPaths.POS_P),
            CarControlPanelGlyph.TRUNK to build(CtlGlyphPaths.TRUNK_N, CtlGlyphPaths.TRUNK_P),
            CarControlPanelGlyph.OFF to build(CtlGlyphPaths.OFF_N, CtlGlyphPaths.OFF_P),
            CarControlPanelGlyph.PERSON to build(CtlGlyphPaths.PERSON_N, CtlGlyphPaths.PERSON_P),
            CarControlPanelGlyph.WIPER to build(CtlGlyphPaths.WIPER_N, CtlGlyphPaths.WIPER_P),
        )
    }

    /**
     * 按素材轮廓填充一个图标。
     *
     * [size] 是目标**高度**：点集 y∈[-1,1]，乘 `u = size / 2` 之后高度正好等于 `size`；
     * 宽度按素材宽高比等比溢出，不会被压扁 —— 与描边分支同一口径，一排不会一大一小。
     */
    private fun fillGlyph(
        canvas: Canvas,
        glyph: CarControlPanelGlyph,
        cx: Float,
        cy: Float,
        size: Float,
        p: Paint,
    ) {
        val path = glyphPaths[glyph] ?: return
        glyphFill.color = p.color
        // 素材轮廓占满 y∈[-1,1]（画出来正好是 size 高），而描边字形大多只画在
        // ±0.75~0.85 的墨迹框里 —— 直接按 size 填会比其他图标大一圈（实拍：座椅
        // 加热 / 通风、前后除霜、灯光、后备箱、行人、雨刷 在快捷面板里明显冒头）。
        // 收一档到 0.72 后，与描边字形的视觉高度一致（LOOP / CAM_360 ≈ 0.7size）。
        val u = size * 0.5f * FILL_SIZE_SCALE
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(u, u)
        canvas.drawPath(path, glyphFill)
        canvas.restore()
    }

    fun draw(canvas: Canvas, glyph: CarControlPanelGlyph, cx: Float, cy: Float, size: Float, p: Paint) {
        // 有素材轮廓的直接填充，不再走下面的描边分支。
        if (glyphPaths.containsKey(glyph)) {
            fillGlyph(canvas, glyph, cx, cy, size, p)
            return
        }
        val u = size / 2f
        fun x(v: Float) = cx + v * u
        fun y(v: Float) = cy + v * u

        /**
         * 小尺寸档（2.0.42）。
         *
         * 胶囊里图标只有 26px —— 56px 上还看得清的三条热浪、两条波浪线，
         * 到这个尺寸会糊成一团（实拍：前除霜在胶囊里像一顶帐篷，窗锁像一辆小车）。
         * 所以复杂字形在 [tiny] 时**主动减笔画**，只留最能认出形状的那两笔；
         * 这也是参考那套图标集的做法：同一语义有 24 / 48 两档线稿，不是等比缩。
         */
        val tiny = size < 34f

        when (glyph) {
            CarControlPanelGlyph.POWER -> {
                // 电源：缺 60° 的圆环 + 顶部竖线
                canvas.drawArc(RectF(x(-0.72f), y(-0.72f), x(0.72f), y(0.72f)), -60f, 300f, false, p)
                canvas.drawLine(x(0f), y(-1f), x(0f), y(-0.18f), p)
            }

            CarControlPanelGlyph.SNOW -> {
                // 雪花：三条过中心的交叉线 + 每条两端的短枝
                for (k in 0 until 3) {
                    val a = Math.toRadians((k * 60).toDouble())
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    canvas.drawLine(x(-dx), y(-dy), x(dx), y(dy), p)
                    for (s in listOf(-1f, 1f)) {
                        val px = dx * s * 0.72f
                        val py = dy * s * 0.72f
                        canvas.drawLine(x(px), y(py), x(px - dy * 0.28f * s), y(py + dx * 0.28f * s), p)
                        canvas.drawLine(x(px), y(py), x(px + dy * 0.28f * s), y(py - dx * 0.28f * s), p)
                    }
                }
            }

            CarControlPanelGlyph.RECIRC -> {
                // 内循环：一个缺口环 + 箭头
                canvas.drawArc(RectF(x(-0.72f), y(-0.72f), x(0.72f), y(0.72f)), 30f, 300f, false, p)
                val path = Path().apply {
                    moveTo(x(0.42f), y(-0.62f))
                    lineTo(x(0.72f), y(-0.45f))
                    lineTo(x(0.5f), y(-0.2f))
                }
                canvas.drawPath(path, p)
            }

            CarControlPanelGlyph.FAN_UP, CarControlPanelGlyph.FAN_DOWN -> {
                // 风扇：外圆 + 三片叶（弧）+ 右下/右上的 +/- 
                val plus = glyph == CarControlPanelGlyph.FAN_UP
                canvas.drawCircle(x(-0.18f), y(-0.18f), u * 0.62f, p)
                canvas.drawCircle(x(-0.18f), y(-0.18f), u * 0.12f, p)
                for (k in 0 until 3) {
                    val a = Math.toRadians((k * 120 + 40).toDouble())
                    val px = x(-0.18f + 0.3f * cos(a).toFloat())
                    val py = y(-0.18f + 0.3f * sin(a).toFloat())
                    canvas.drawLine(x(-0.18f), y(-0.18f), px, py, p)
                }
                // +/- 符号放在右下角
                val sx = x(0.62f)
                val sy = y(0.62f)
                canvas.drawLine(sx - u * 0.22f, sy, sx + u * 0.22f, sy, p)
                if (plus) canvas.drawLine(sx, sy - u * 0.22f, sx, sy + u * 0.22f, p)
            }

            CarControlPanelGlyph.STEER_HEAT -> {
                // 2026-12-14（对齐车友版）：方向盘加热 —— 解析绘制。
                // 外圈中心略低（0.22）给上方三条热浪让位，轮毂 + 左右辐条 + 下辐条，
                // 热浪与座椅加热同一笔画（S 形二次曲线）。
                val sw0 = p.strokeWidth
                val cap0 = p.strokeCap
                val join0 = p.strokeJoin
                p.strokeWidth = 0.16f * u
                p.strokeCap = Paint.Cap.ROUND
                p.strokeJoin = Paint.Join.ROUND
                canvas.drawCircle(x(0f), y(0.22f), 0.70f * u, p)
                canvas.drawCircle(x(0f), y(0.22f), 0.20f * u, p)
                canvas.drawLine(x(-0.70f), y(0.22f), x(-0.20f), y(0.22f), p)
                canvas.drawLine(x(0.20f), y(0.22f), x(0.70f), y(0.22f), p)
                canvas.drawLine(x(0f), y(0.42f), x(0f), y(0.92f), p)
                for (i in 0 until 3) {
                    val xc = -0.38f + i * 0.38f
                    canvas.drawPath(
                        Path().apply {
                            moveTo(x(xc), y(-0.92f))
                            quadTo(x(xc + 0.13f), y(-0.85f), x(xc), y(-0.78f))
                            quadTo(x(xc - 0.13f), y(-0.71f), x(xc), y(-0.64f))
                        },
                        p,
                    )
                }
                p.strokeWidth = sw0
                p.strokeCap = cap0
                p.strokeJoin = join0
            }

            CarControlPanelGlyph.PANEL -> {
                // 空调面板：圆角矩形 + 两条横线 + 一个旋钮
                canvas.drawRoundRect(RectF(x(-0.85f), y(-0.62f), x(0.85f), y(0.62f)), u * 0.2f, u * 0.2f, p)
                canvas.drawLine(x(-0.55f), y(-0.18f), x(0.55f), y(-0.18f), p)
                canvas.drawCircle(x(-0.3f), y(0.26f), u * 0.16f, p)
                canvas.drawLine(x(0.12f), y(0.26f), x(0.6f), y(0.26f), p)
            }

            CarControlPanelGlyph.SEAT_HEAT, CarControlPanelGlyph.SEAT_VENT -> {
                // 座椅侧视（2.0.45，按用户给的参考图重画）。
                //
                // 参考图是一对同族图标：**加热 = 座椅 + 三支向上箭头**、
                // **通风 = 座椅 + 座位上方一朵四瓣风扇**。两者共用同一张座椅，
                // 靠「垫面上方放了什么」区分语义 —— 这比上一版「热浪 vs 风线」强得多，
                // 那一版两条曲线在 56px 上完全同形，用户直接说「通风画成加热了」。
                //
                // 座椅本体回到**一笔闭合轮廓**：上一版为了躲 `close()` 拉出的斜线，
                // 拆成了两个分离的圆角矩形，结果那道缝在 56px 上读成「被切开的两个盒子」。
                // 参考图里座椅是一个整体的 L 形：垫面平、靠背向右上方扬起、顶端一小段斜切。
                // 闭合路径 + `strokeJoin = ROUND`（画笔在调用方已设）转角圆润，没有多余斜线。
                val seat = Path().apply {
                    moveTo(x(-0.74f), y(0.24f)) // 垫面左端
                    lineTo(x(0.00f), y(0.24f)) // 垫面右端 = 靠背前脸起点
                    lineTo(x(0.50f), y(-0.70f)) // 靠背前脸（向右上扬起）
                    lineTo(x(0.74f), y(-0.66f)) // 靠背顶端斜切
                    lineTo(x(0.24f), y(0.54f)) // 靠背后沿落回垫底
                    lineTo(x(-0.74f), y(0.54f)) // 垫底
                    close() // 垫面左侧立边
                }
                canvas.drawPath(seat, p)

                if (glyph == CarControlPanelGlyph.SEAT_HEAT) {
                    // 三支向上箭头，立在垫面上（垫面 y = 0.24），箭头尖在靠背半高处。
                    // 26px 档只留两支：箭头的两个斜笔在 26px 会糊成实心三角。
                    val count = if (tiny) 2 else 3
                    val gap = if (tiny) 0.26f else 0.20f
                    val first = if (tiny) -0.52f else -0.50f
                    val tipY = -0.50f
                    for (k in 0 until count) {
                        val ax = first + k * gap
                        canvas.drawLine(x(ax), y(0.26f), x(ax), y(tipY), p)
                        canvas.drawLine(x(ax), y(tipY), x(ax - 0.09f), y(tipY + 0.22f), p)
                        canvas.drawLine(x(ax), y(tipY), x(ax + 0.09f), y(tipY + 0.22f), p)
                    }
                } else {
                    // 四瓣风扇：四片泪滴形花瓣从一个花心向外展开（指向四个斜角，与参考图一致）。
                    // 不用「四个整圆叠」—— 描边下圆与圆之间的相交弧会在 56px 上糊成一团。
                    val fcx = -0.34f
                    val fcy = -0.56f
                    if (tiny) {
                        // 26px 档：花瓣会互相吃掉，退化成一个圈 + 花心，仍是「风扇」的抽象
                        canvas.drawCircle(x(fcx), y(fcy), u * 0.22f, p)
                        canvas.drawCircle(x(fcx), y(fcy), u * 0.05f, p)
                    } else {
                        for (k in 0 until 4) {
                            val a = Math.toRadians((45.0 + k * 90.0))
                            val dx = cos(a).toFloat()
                            val dy = sin(a).toFloat()
                            val nx = -dy
                            val ny = dx
                            val petal = Path().apply {
                                moveTo(x(fcx), y(fcy))
                                quadTo(
                                    x(fcx + dx * 0.30f + nx * 0.26f),
                                    y(fcy + dy * 0.30f + ny * 0.26f),
                                    x(fcx + dx * 0.44f),
                                    y(fcy + dy * 0.44f),
                                )
                                quadTo(
                                    x(fcx + dx * 0.30f - nx * 0.26f),
                                    y(fcy + dy * 0.30f - ny * 0.26f),
                                    x(fcx),
                                    y(fcy),
                                )
                            }
                            canvas.drawPath(petal, p)
                        }
                    }
                }
            }

            CarControlPanelGlyph.LAMP_LOW, CarControlPanelGlyph.LAMP_HIGH -> {
                // 车灯：左半圆灯罩 + 向右的光束
                val lamp = Path().apply {
                    moveTo(x(-0.75f), y(-0.42f))
                    lineTo(x(-0.3f), y(-0.42f))
                    quadTo(x(0.05f), y(0f), x(-0.3f), y(0.42f))
                    lineTo(x(-0.75f), y(0.42f))
                    close()
                }
                canvas.drawPath(lamp, p)
                if (glyph == CarControlPanelGlyph.LAMP_LOW) {
                    // 近光：光束向下压
                    for (k in 0 until 3) {
                        canvas.drawLine(x(0.18f), y(-0.28f + k * 0.28f), x(0.78f), y(0.06f + k * 0.28f), p)
                    }
                } else {
                    // 远光：光束水平
                    for (k in 0 until 3) {
                        canvas.drawLine(x(0.18f), y(-0.26f + k * 0.26f), x(0.82f), y(-0.26f + k * 0.26f), p)
                    }
                }
            }

            CarControlPanelGlyph.FOG_F, CarControlPanelGlyph.FOG_R -> {
                // 雾灯：灯罩 + 横线穿过（前雾三条短横，后雾一条横 + 点）
                val lamp = Path().apply {
                    moveTo(x(-0.8f), y(-0.45f))
                    lineTo(x(-0.35f), y(-0.45f))
                    quadTo(x(0f), y(0f), x(-0.35f), y(0.45f))
                    lineTo(x(-0.8f), y(0.45f))
                    close()
                }
                canvas.drawPath(lamp, p)
                if (glyph == CarControlPanelGlyph.FOG_F) {
                    for (k in 0 until 3) {
                        canvas.drawLine(x(0.12f), y(0.02f + k * 0.3f), x(0.8f), y(0.02f + k * 0.3f), p)
                    }
                } else {
                    canvas.drawLine(x(0.1f), y(0.1f), x(0.82f), y(0.1f), p)
                    canvas.drawCircle(x(0.45f), y(-0.35f), u * 0.14f, p)
                }
            }

            CarControlPanelGlyph.POS -> {
                // 示廓灯：中心小灯 + 两侧引出的短线
                canvas.drawCircle(cx, cy, u * 0.26f, p)
                canvas.drawLine(x(-0.85f), cy, x(-0.4f), cy, p)
                canvas.drawLine(x(0.4f), cy, x(0.85f), cy, p)
            }

            CarControlPanelGlyph.AUTO -> {
                // 自动大灯：圆环里一个 A
                canvas.drawCircle(cx, cy, u * 0.85f, p)
                val a = Path().apply {
                    moveTo(x(-0.2f), y(0.4f))
                    lineTo(x(0f), y(-0.42f))
                    lineTo(x(0.2f), y(0.4f))
                }
                canvas.drawPath(a, p)
                canvas.drawLine(x(-0.11f), y(0.14f), x(0.11f), y(0.14f), p)
            }

            CarControlPanelGlyph.OFF -> {
                // 全关：圆环 + 斜杠
                canvas.drawCircle(cx, cy, u * 0.8f, p)
                canvas.drawLine(x(-0.55f), y(0.55f), x(0.55f), y(-0.55f), p)
            }

            CarControlPanelGlyph.WHEEL -> {
                // 方向盘：外圆 + 中心小圆 + 三根辐条
                canvas.drawCircle(cx, cy, u * 0.82f, p)
                canvas.drawCircle(cx, cy, u * 0.22f, p)
                canvas.drawLine(cx, y(-0.82f), cx, y(-0.22f), p)
                canvas.drawLine(x(-0.78f), y(0.3f), x(-0.2f), y(0.1f), p)
                canvas.drawLine(x(0.78f), y(0.3f), x(0.2f), y(0.1f), p)
            }

            CarControlPanelGlyph.SHIELD -> {
                // 盾：上半矩形 + 下方收尖
                val path = Path().apply {
                    moveTo(x(-0.62f), y(-0.68f))
                    lineTo(x(0.62f), y(-0.68f))
                    lineTo(x(0.62f), y(0.05f))
                    quadTo(x(0.5f), y(0.62f), x(0f), y(0.85f))
                    quadTo(x(-0.5f), y(0.62f), x(-0.62f), y(0.05f))
                    close()
                }
                canvas.drawPath(path, p)
            }

            CarControlPanelGlyph.MOON -> {
                // 月牙：大圆减去偏移圆（用两段弧拼）
                val path = Path().apply {
                    addArc(RectF(x(-0.75f), y(-0.75f), x(0.75f), y(0.75f)), 60f, 240f)
                }
                canvas.drawPath(path, p)
                canvas.drawArc(
                    RectF(x(-0.25f), y(-0.9f), x(1.05f), y(0.4f)), 120f, 220f, false, p,
                )
            }

            CarControlPanelGlyph.EYE -> {
                // 眼睛：两段弧 + 瞳孔
                val top = Path().apply {
                    moveTo(x(-0.85f), y(0.12f))
                    quadTo(x(0f), y(-0.72f), x(0.85f), y(0.12f))
                }
                val bottom = Path().apply {
                    moveTo(x(-0.85f), y(0.12f))
                    quadTo(x(0f), y(0.8f), x(0.85f), y(0.12f))
                }
                canvas.drawPath(top, p)
                canvas.drawPath(bottom, p)
                canvas.drawCircle(cx, y(0.1f), u * 0.22f, p)
            }

            CarControlPanelGlyph.TENT -> {
                // 帐篷：三角 + 底边 + 中缝
                val path = Path().apply {
                    moveTo(x(0f), y(-0.75f))
                    lineTo(x(0.85f), y(0.6f))
                    lineTo(x(-0.85f), y(0.6f))
                    close()
                }
                canvas.drawPath(path, p)
                canvas.drawLine(x(0f), y(-0.75f), x(0f), y(0.6f), p)
            }

            CarControlPanelGlyph.BATTERY -> {
                // 电池：外框 + 右侧凸点 + 内部两格电
                canvas.drawRoundRect(
                    RectF(x(-0.85f), y(-0.45f), x(0.65f), y(0.45f)), u * 0.14f, u * 0.14f, p,
                )
                canvas.drawLine(x(0.65f), y(-0.2f), x(0.85f), y(-0.2f), p)
                canvas.drawLine(x(0.85f), y(-0.2f), x(0.85f), y(0.2f), p)
                canvas.drawLine(x(0.65f), y(0.2f), x(0.85f), y(0.2f), p)
                canvas.drawLine(x(-0.45f), y(-0.2f), x(-0.45f), y(0.2f), p)
                canvas.drawLine(x(-0.1f), y(-0.2f), x(-0.1f), y(0.2f), p)
            }

            CarControlPanelGlyph.LEAF -> {
                // 叶子：两段弧交汇 + 叶脉
                val path = Path().apply {
                    moveTo(x(-0.7f), y(0.7f))
                    quadTo(x(-0.5f), y(-0.85f), x(0.75f), y(-0.6f))
                    quadTo(x(0.6f), y(0.55f), x(-0.7f), y(0.7f))
                    close()
                }
                canvas.drawPath(path, p)
                canvas.drawLine(x(-0.62f), y(0.62f), x(0.3f), y(-0.2f), p)
            }

            CarControlPanelGlyph.LOCK -> {
                // 锁：锁梁 + 锁体
                canvas.drawArc(
                    RectF(x(-0.5f), y(-0.95f), x(0.5f), y(0.05f)), 180f, 180f, false, p,
                )
                canvas.drawRoundRect(
                    RectF(x(-0.72f), y(-0.1f), x(0.72f), y(0.72f)), u * 0.16f, u * 0.16f, p,
                )
            }

            CarControlPanelGlyph.GLOW -> {
                // 氛围灯：中心圆 + 八道放射线
                canvas.drawCircle(cx, cy, u * 0.3f, p)
                for (k in 0 until 8) {
                    val a = Math.toRadians((k * 45).toDouble())
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    canvas.drawLine(x(dx * 0.55f), y(dy * 0.55f), x(dx * 0.9f), y(dy * 0.9f), p)
                }
            }

            CarControlPanelGlyph.PERSON -> {
                // 行人：头 + 肩
                canvas.drawCircle(cx, y(-0.42f), u * 0.24f, p)
                canvas.drawArc(
                    RectF(x(-0.55f), y(-0.05f), x(0.55f), y(0.95f)), 180f, 180f, false, p,
                )
            }

            CarControlPanelGlyph.HOME -> {
                // 房子：屋顶 + 房体
                val roof = Path().apply {
                    moveTo(x(-0.85f), y(-0.05f))
                    lineTo(x(0f), y(-0.8f))
                    lineTo(x(0.85f), y(-0.05f))
                }
                canvas.drawPath(roof, p)
                canvas.drawLine(x(-0.62f), y(-0.05f), x(-0.62f), y(0.72f), p)
                canvas.drawLine(x(0.62f), y(-0.05f), x(0.62f), y(0.72f), p)
                canvas.drawLine(x(-0.62f), y(0.72f), x(0.62f), y(0.72f), p)
            }

            CarControlPanelGlyph.WINDOW_LOCK -> {
                // 车窗锁（2.0.42 与 WINDOW_CLOSE/OPEN 统一窗形）：上圆角窗 + 窗内一把锁。
                if (tiny) {
                    // 26px 下「窗框 + 小锁」会糊成一个带点的方块（实拍就是），
                    // 改成「窗台横线 + 一把锁」：两个元素各自清楚，也不和童锁重样。
                    canvas.drawLine(x(-0.9f), y(-0.52f), x(0.9f), y(-0.52f), p)
                    canvas.drawArc(
                        RectF(x(-0.3f), y(-0.36f), x(0.3f), y(0.18f)), 180f, 180f, false, p,
                    )
                    canvas.drawRoundRect(
                        RectF(x(-0.44f), y(-0.08f), x(0.44f), y(0.62f)), u * 0.12f, u * 0.12f, p,
                    )
                    return
                }
                val frame = Path().apply {
                    moveTo(x(-0.86f), y(0.5f))
                    lineTo(x(-0.86f), y(-0.24f))
                    quadTo(x(-0.86f), y(-0.46f), x(-0.64f), y(-0.46f))
                    lineTo(x(0.64f), y(-0.46f))
                    quadTo(x(0.86f), y(-0.46f), x(0.86f), y(-0.24f))
                    lineTo(x(0.86f), y(0.5f))
                    close()
                }
                canvas.drawPath(frame, p)
                // 锁梁（上半圆）+ 锁体
                canvas.drawArc(
                    RectF(x(-0.24f), y(-0.2f), x(0.24f), y(0.28f)), 180f, 180f, false, p,
                )
                canvas.drawRoundRect(
                    RectF(x(-0.34f), y(0.04f), x(0.34f), y(0.46f)), u * 0.12f, u * 0.12f, p,
                )
            }

            CarControlPanelGlyph.TRUNK -> {
                // 后备箱：车尾下沿 + 抬起 30° 的尾门 + 向上的动作箭头
                canvas.drawLine(x(-0.78f), y(0.5f), x(0.62f), y(0.5f), p)
                canvas.drawLine(x(-0.78f), y(0.5f), x(-0.78f), y(0.78f), p)
                canvas.drawLine(x(-0.78f), y(0.78f), x(0.3f), y(0.78f), p)
                // 尾门（斜线）与门缝
                val lid = Path().apply {
                    moveTo(x(-0.78f), y(0.5f))
                    lineTo(x(0.1f), y(-0.62f))
                    lineTo(x(0.62f), y(-0.62f))
                    lineTo(x(0.62f), y(-0.34f))
                    lineTo(x(0.02f), y(-0.34f))
                }
                canvas.drawPath(lid, p)
                // 动作箭头（向右上）
                canvas.drawLine(x(0.4f), y(0.3f), x(0.8f), y(0.3f), p)
                canvas.drawLine(x(0.8f), y(0.3f), x(0.62f), y(0.14f), p)
                canvas.drawLine(x(0.8f), y(0.3f), x(0.62f), y(0.46f), p)
            }
            CarControlPanelGlyph.MIRROR -> {
                // 后视镜折叠：镜壳（右侧圆角矩形）+ 折线箭头（向内收）
                canvas.drawRoundRect(
                    RectF(x(-0.25f), y(-0.5f), x(0.9f), y(0.32f)), u * 0.14f, u * 0.14f, p,
                )
                // 镜杆
                canvas.drawLine(x(-0.25f), y(-0.05f), x(-0.75f), y(-0.05f), p)
                // 折叠箭头：从右往左折进来
                canvas.drawLine(x(0.62f), y(0.72f), x(-0.05f), y(0.72f), p)
                canvas.drawLine(x(-0.05f), y(0.72f), x(0.2f), y(0.5f), p)
                canvas.drawLine(x(-0.05f), y(0.72f), x(0.2f), y(0.94f), p)
            }

            CarControlPanelGlyph.MIRROR_HEAT -> {
                // 后视镜加热：镜壳 + 三段热浪
                canvas.drawRoundRect(
                    RectF(x(-0.9f), y(-0.55f), x(0.35f), y(0.2f)), u * 0.14f, u * 0.14f, p,
                )
                canvas.drawLine(x(0.35f), y(-0.05f), x(0.85f), y(-0.05f), p)
                // 波浪：画成三段向上折的线
                for (k in 0 until 3) {
                    val dx = -0.45f + k * 0.45f
                    val wave = Path().apply {
                        moveTo(x(dx), y(0.72f))
                        lineTo(x(dx + 0.16f), y(0.52f))
                        lineTo(x(dx + 0.32f), y(0.72f))
                    }
                    canvas.drawPath(wave, p)
                }
            }

            CarControlPanelGlyph.WIPER -> {
                // 雨刷维护：挡风玻璃下沿 + 立起的雨刷臂 + 两滴水
                canvas.drawLine(x(-0.9f), y(0.62f), x(0.9f), y(0.62f), p)
                // 雨刷臂：从右下角斜向左上立起
                canvas.drawLine(x(-0.55f), y(0.55f), x(0.45f), y(-0.55f), p)
                // 刮片
                canvas.drawLine(x(0.2f), y(-0.8f), x(0.68f), y(-0.3f), p)
                // 水滴
                canvas.drawCircle(x(-0.62f), y(-0.18f), u * 0.09f, p)
                canvas.drawCircle(x(-0.3f), y(-0.5f), u * 0.09f, p)
            }

            // ------------------------------------------------ 2.0.42 新增（快捷面板重绘）

            CarControlPanelGlyph.WINDOW_CLOSE, CarControlPanelGlyph.WINDOW_OPEN -> {
                // 车窗：上圆角、下平角的窗形（梯形太「箱子」，圆角才读成车窗）
                val frame = Path().apply {
                    moveTo(x(-0.82f), y(0.48f))
                    lineTo(x(-0.82f), y(-0.3f))
                    quadTo(x(-0.82f), y(-0.52f), x(-0.6f), y(-0.52f))
                    lineTo(x(0.6f), y(-0.52f))
                    quadTo(x(0.82f), y(-0.52f), x(0.82f), y(-0.3f))
                    lineTo(x(0.82f), y(0.48f))
                    close()
                }
                canvas.drawPath(frame, p)
                if (glyph == CarControlPanelGlyph.WINDOW_CLOSE) {
                    // 关：玻璃已升到顶（横线贴在上沿）+ 一枚**向上**的箭头
                    //
                    // 为什么一定要箭头：只有「框 + 一条横线」的画法在实拍里读成抽屉/盒子。
                    // 箭头给的是动作：向上 = 玻璃升起 = 关上；向下 = 玻璃降下 = 留缝。
                    canvas.drawLine(x(-0.66f), y(-0.16f), x(0.66f), y(-0.16f), p)
                    canvas.drawLine(x(0f), y(0.4f), x(0f), y(0.1f), p)
                    canvas.drawLine(x(0f), y(0.1f), x(-0.16f), y(0.26f), p)
                    canvas.drawLine(x(0f), y(0.1f), x(0.16f), y(0.26f), p)
                } else {
                    // 透气：玻璃落到一半（横线居中偏下）+ 一枚**向下**的箭头
                    canvas.drawLine(x(-0.72f), y(0.08f), x(0.72f), y(0.08f), p)
                    canvas.drawLine(x(0f), y(0.2f), x(0f), y(0.56f), p)
                    canvas.drawLine(x(0f), y(0.56f), x(-0.16f), y(0.4f), p)
                    canvas.drawLine(x(0f), y(0.56f), x(0.16f), y(0.4f), p)
                }
            }

            CarControlPanelGlyph.DEFROST_FRONT -> {
                // 前除霜：前风挡（更扁的梯形）+ 热浪（小尺寸只留一条）
                val ws = Path().apply {
                    moveTo(x(-0.4f), y(-0.62f))
                    lineTo(x(0.4f), y(-0.62f))
                    lineTo(x(0.82f), y(0.42f))
                    lineTo(x(-0.82f), y(0.42f))
                    close()
                }
                canvas.drawPath(ws, p)
                val rows = if (tiny) 1 else 2
                for (row in 0 until rows) {
                    val wy = -0.06f + row * 0.34f
                    val wave = Path().apply {
                        moveTo(x(-0.5f), y(wy))
                        quadTo(x(-0.17f), y(wy - 0.18f), x(0.16f), y(wy))
                        quadTo(x(0.34f), y(wy + 0.12f), x(0.5f), y(wy))
                    }
                    canvas.drawPath(wave, p)
                }
            }

            CarControlPanelGlyph.DEFROST_REAR -> {
                // 后除霜：后窗（圆角矩形）+ 竖热浪（小尺寸只留中间一条）
                canvas.drawRoundRect(
                    RectF(x(-0.8f), y(-0.56f), x(0.8f), y(0.56f)), u * 0.12f, u * 0.12f, p,
                )
                val cols = if (tiny) 1 else 3
                val start = if (tiny) 0f else -0.4f
                for (k in 0 until cols) {
                    val wx = start + k * 0.4f
                    val wave = Path().apply {
                        moveTo(x(wx), y(-0.34f))
                        quadTo(x(wx + 0.1f), y(-0.17f), x(wx), y(0f))
                        quadTo(x(wx - 0.1f), y(0.17f), x(wx), y(0.34f))
                    }
                    canvas.drawPath(wave, p)
                }
            }

            CarControlPanelGlyph.LOOP -> {
                // 内外循环：一个整圈的循环箭头（带一枚箭头）。
                //
                // 第一版画的是「两个互相带的环 + 两枚箭头」，56px 上环与箭头叠在一起，
                // 实拍像一团乱线。单个循环箭头笔画最少、语义最直（空调面板上的循环
                // 键也长这样），小尺寸下也不糊。
                val r = 0.68f
                val rect = RectF(x(-r), y(-r), x(r), y(r))
                // 从 40° 顺时针走 300°，右上留个缺口给箭头
                canvas.drawArc(rect, 40f, 300f, false, p)
                // 箭头挂在 40° 那一端：切线方向朝下（顺时针收尾）
                val a = Math.toRadians(40.0)
                val ex = (r * cos(a)).toFloat()
                val ey = (r * sin(a)).toFloat()
                val arrow = Path().apply {
                    moveTo(x(ex - 0.3f), y(ey - 0.02f))
                    lineTo(x(ex), y(ey))
                    lineTo(x(ex - 0.18f), y(ey - 0.3f))
                }
                canvas.drawPath(arrow, p)
            }

            CarControlPanelGlyph.CAM_360 -> {
                // 360 全景：车头正视 + 上方一段环视弧（小尺寸只留车，弧会糊成一顶帽子）
                val body = Path().apply {
                    moveTo(x(-0.66f), y(0.38f))
                    lineTo(x(-0.52f), y(-0.1f))
                    lineTo(x(-0.24f), y(-0.38f))
                    lineTo(x(0.24f), y(-0.38f))
                    lineTo(x(0.52f), y(-0.1f))
                    lineTo(x(0.66f), y(0.38f))
                }
                canvas.drawPath(body, p)
                canvas.drawLine(x(-0.66f), y(0.38f), x(0.66f), y(0.38f), p)
                // 车灯
                canvas.drawLine(x(-0.54f), y(0.08f), x(-0.36f), y(0.08f), p)
                canvas.drawLine(x(0.36f), y(0.08f), x(0.54f), y(0.08f), p)
                if (!tiny) {
                    canvas.drawArc(
                        RectF(x(-0.86f), y(-0.98f), x(0.86f), y(0.32f)), 202f, 136f, false, p,
                    )
                }
            }

            CarControlPanelGlyph.WIFI -> {
                // Wi-Fi：三层向上拱的弧 + 底部圆点
                val radii = floatArrayOf(0.24f, 0.50f, 0.76f)
                for (r in radii) {
                    canvas.drawArc(
                        RectF(x(-r), y(0.58f - r), x(r), y(0.58f + r)),
                        -135f, 90f, false, p,
                    )
                }
                canvas.drawCircle(x(0f), y(0.68f), u * 0.11f, p)
            }

            CarControlPanelGlyph.BLUETOOTH -> {
                // 蓝牙：竖线 + 右侧两个折角 + 左侧斜线
                canvas.drawLine(x(0f), y(-0.86f), x(0f), y(0.86f), p)
                val rune = Path().apply {
                    moveTo(x(0f), y(-0.86f))
                    lineTo(x(0.56f), y(-0.38f))
                    lineTo(x(-0.46f), y(0.38f))
                    moveTo(x(0f), y(0.86f))
                    lineTo(x(0.56f), y(0.38f))
                    lineTo(x(-0.46f), y(-0.38f))
                }
                canvas.drawPath(rune, p)
            }

            CarControlPanelGlyph.SUN -> {
                // 白天：圆 + 八道短射线
                canvas.drawCircle(cx, cy, u * 0.42f, p)
                for (k in 0 until 8) {
                    val a = Math.toRadians((k * 45).toDouble())
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    canvas.drawLine(x(dx * 0.64f), y(dy * 0.64f), x(dx * 0.9f), y(dy * 0.9f), p)
                }
            }

            CarControlPanelGlyph.BOLT -> {
                // 强制保电：闪电轮廓
                val bolt = Path().apply {
                    moveTo(x(0.18f), y(-0.9f))
                    lineTo(x(-0.48f), y(0.08f))
                    lineTo(x(-0.04f), y(0.08f))
                    lineTo(x(-0.2f), y(0.9f))
                    lineTo(x(0.48f), y(-0.12f))
                    lineTo(x(0.04f), y(-0.12f))
                    close()
                }
                canvas.drawPath(bolt, p)
            }
        }
    }
}

/**
 * 图标枚举（2.0.20 起实体定义搬到 [com.cardesk.launcher.core.CtlGlyph]）。
 *
 * 搬家的原因：快捷车控清单在 core，桌面卡片 / Dock 槽位都按清单里的
 * `glyph` 取图标；core 不能反向依赖 ui，所以枚举只能落在 core，
 * 这里留一个别名让面板与旧代码原样编译。
 */
internal typealias CarControlPanelGlyph = com.cardesk.launcher.core.CtlGlyph
