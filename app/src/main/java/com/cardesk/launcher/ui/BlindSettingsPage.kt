package com.cardesk.launcher.ui

import android.content.Context
import com.cardesk.launcher.blind.AisParkedAccess
import com.cardesk.launcher.blind.AisParkedPanel
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.blind.BlindPreviewEdit
import com.cardesk.launcher.blind.BlindDemoPlayback
import com.cardesk.launcher.blind.BlindPreviewSettings as Config
import com.cardesk.launcher.core.diagnostics.BlindFirmwareReader
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.perm.PermId
import com.cardesk.launcher.core.perm.PermissionCenter
import com.cardesk.launcher.ui.anim.Motion

/** SettingsOverlay-owned preview editor; no OEM source, vehicle display, shell or permission acquisition. */
internal class BlindSettingsPage(
    private val context: Context,
    private val prefs: Prefs,
    private val pal: Palette,
    private val root: FrameLayout,
    private val page: LinearLayout,
    private val scale: (Int) -> Int,
    private val text: (CharSequence, Float, Int, Boolean) -> TextView,
    private val button: (String, Boolean) -> TextView,
    private val slider: (LinearLayout, String, Int, Int, Int, String, Int, () -> Unit, (Int) -> Unit) -> Unit,
    private val bottomReserve: Int,
    private val permissionCenter: () -> Unit,
    private val parkedAccess: AisParkedAccess? = null,
) {
    private var parked: AisParkedPanel? = null
    private var modal: FrameLayout? = null
    private var edit: BlindPreviewEdit? = null
    private var activeDemo: BlindDemoTexture? = null
    private fun stopDemo() {
        val demo = activeDemo ?: return
        activeDemo = null
        demo.stop()
        (demo.parent as? android.view.ViewGroup)?.removeView(demo)
    }
    private fun read() = Config.decode(runCatching { prefs.stringValue(Config.PREF_KEY, "") }.getOrDefault(""))
    private fun edit() = BlindPreviewEdit(read()) { prefs.setStringValue(Config.PREF_KEY, Config.encode(it)) }

    fun dispose() {
        parked?.cancel()
        stopDemo()
        edit?.cancel()
        edit = null
        modal?.let { root.removeView(it) }
        modal = null
    }

    private fun col() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun panel() = col().apply {
        background = Ui.round(pal.surfaceSoft, scale(16).toFloat(), 1f, Skin.GLASS_STROKE)
        setPadding(scale(16), scale(12), scale(16), scale(12))
    }
    // makeButton carries the common SettingsOverlay action mark. Match its 24px bottom spacing
    // whether an action is stacked or in a weighted row; plain labels/cards remain compact.
    private fun actionBottomGap(child: View): Int =
        if (child.tag === SettingsOverlay.ACTION_BUTTON_MARK) scale(24) else 0

    private fun add(parent: LinearLayout, child: View, gap: Int = 0, height: Int = -2) {
        parent.addView(child, LinearLayout.LayoutParams(-1, height).also {
            it.topMargin = scale(gap)
            it.bottomMargin = actionBottomGap(child)
        })
    }
    private fun half(parent: LinearLayout, child: View, gap: Int = 0, height: Int = -2, weight: Float = 1f) {
        parent.addView(child, LinearLayout.LayoutParams(0, height, weight).also {
            it.leftMargin = scale(gap)
            it.bottomMargin = actionBottomGap(child)
        })
    }
    private fun label(parent: LinearLayout, value: String, size: Float = 16f, color: Int = pal.textDim,
                      bold: Boolean = false, gap: Int = 0) =
        text(value, size, color, bold).also { add(parent, it, gap) }
    private fun action(value: String, primary: Boolean = false, click: (() -> Unit)? = null) =
        button(value, primary).apply {
            isEnabled = click != null
            if (click != null) setOnClickListener { click() }
            else { alpha = 0.55f; isClickable = false }
        }

    fun render() {
        val state = panel()
        val head = row()
        val status = col()
        label(status, "乐盯补盲  ·  C11 专用", 18f, pal.text, true)
        label(status, "未接通", 32f, pal.warn, true, 2)
        label(status, "配置预览 · 本机来源和权限待核实")
        half(head, status, weight = 0.95f)
        val permission = col()
        label(permission, "桌面既有授权（非实时）", 18f, pal.text, true)
        val snapshot = PermissionCenter.lastSnapshot
        fun last(id: PermId): String {
            val item = snapshot.filter { it.id == id }.singleOrNull() ?: return "待核实"
            return when { item.unconfirmed -> "待核实"; item.granted -> "上次已授权"; else -> "上次未授权" }
        }
        label(permission, "悬浮窗：${last(PermId.OVERLAY)}　无障碍：${last(PermId.ACCESSIBILITY)}", gap = 3)
        add(permission, action("前往现有权限中心 ›", click = permissionCenter), 8, scale(52))
        label(permission, "仅复用当前有效权限 · 不自动提权")
        half(head, permission, 16, weight = 1.45f)
        add(state, head)
        val quick = row()
        val access = parkedAccess
        val preview = if (access == null) action("启用补盲（未接通）") else action("驻车预览 15 秒") {
            dispose()
            val panel = AisParkedPanel(context, access) {
                val old = parked
                parked = null
                if (old != null) root.removeView(old)
            }
            parked = panel
            root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        }
        half(quick, preview, height = scale(52))
        half(quick, action("雨夜配置") { showWindows(Config.Mode.RAIN, "雨夜窗口设置") }, 8, scale(52))
        half(quick, action("左右常显（未接通）"), 8, scale(52))
        half(quick, action("待机节能配置") { showVideo() }, 8, scale(52))
        add(state, quick, 12)
        add(page, state)
        fun tile(title: String, description: String, detail: String, kind: Diagram.Kind, enabled: Boolean,
                 click: (() -> Unit)? = null): LinearLayout = panel().apply {
            label(this, title + if (enabled) "  ›" else "  · 待接入", 22f, pal.text, true)
            add(this, Diagram(context, pal, kind), 6, scale(96))
            label(this, description, 17f, pal.text)
            label(this, detail, 14f, pal.textDim, gap = 4)
            if (enabled && click != null) {
                isClickable = true
                Motion.press(this)
                setOnClickListener { click() }
            }
        }
        val top = row().apply { gravity = Gravity.TOP }
        half(top, tile("左右窗口设置", "独立调整位置、尺寸和视角", "镜像 · 旋转 · 延时显示 · 同步尺寸", Diagram.Kind.SIDES, true) {
            showWindows(Config.Mode.NORMAL, "左右窗口设置")
        })
        half(top, tile("仪表屏设置", "仪表画面暂不接入", "不新增投屏权限或运行入口", Diagram.Kind.DISPLAY, false), 12)
        add(page, top, 12)
        val bottom = row().apply { gravity = Gravity.TOP }
        half(bottom, tile("窄路辅助", "左右近车身区域 · 双窗示意", "窄路与雨夜窗口独立配置", Diagram.Kind.SIDES, true) {
            showWindows(Config.Mode.NARROW, "窄路辅助窗口")
        })
        half(bottom, tile("视频来源与画质", read().source.label + " · 预览偏好",
            "仅 C11 两种协议 · 解码 · 画质 · 待机优化", Diagram.Kind.SETTINGS, true) { showVideo() }, 12)
        add(page, bottom, 12)
        label(page, "原厂 360 / 倒车 / 录像优先 · 固定安全规则　｜　无真实摄像头画面", 16f, pal.warn, gap = 12)
    }

    /** In-overlay modal; Back, Esc, close, page switch and teardown all discard unsaved draft. */
    private fun showModal(title: String, reset: (BlindPreviewEdit) -> Unit, builder: (LinearLayout, BlindPreviewEdit, () -> Unit) -> Unit) {
        dispose()
        val session = edit()
        edit = session
        val shade = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (event.action == KeyEvent.ACTION_UP) dispose()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            isClickable = true
            isFocusableInTouchMode = true
        }
        modal = shade
        val card = col().apply {
            setPadding(scale(24), scale(18), scale(24), scale(18))
            background = Ui.round(pal.surfaceStrong, scale(22).toFloat(), 1f, pal.accent)
            isClickable = true
        }
        val header = row()
        val heading = col()
        label(heading, title, 26f, pal.text, true)
        label(heading, "配置预览 · 未接通 · 示意非实时", 16f, pal.warn)
        half(header, heading, weight = 5f)
        half(header, action("×") { dispose() }, 8, scale(48), weight = 0.6f)
        add(card, header)
        val body = col()
        val scroll = ScrollView(context).apply { isFillViewport = false; addView(body, FrameLayout.LayoutParams(-1, -2)) }
        card.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).also { it.topMargin = scale(8) })
        fun rebuild() {
            stopDemo()
            val top = scroll.scrollY
            body.removeAllViews()
            builder(body, session, ::rebuild)
            scroll.post { scroll.scrollTo(0, top) }
        }
        rebuild()
        val footer = row()
        half(footer, action("恢复默认设置") { reset(session); rebuild() }, height = scale(56))
        half(footer, action("返回") { dispose() }, 10, scale(56))
        half(footer, action("保存设置（预览）", true) {
            // Keep draft visible on failure; never invoke global settings apply or any runtime action.
            runCatching { session.save() }.onSuccess {
                dispose()
                page.removeAllViews()
                render()
            }.onFailure {
                android.widget.Toast.makeText(context, "预览设置保存失败", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, 10, scale(56))
        add(card, footer, 10)
        val actualWidth = root.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val actualHeight = root.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        shade.addView(card, FrameLayout.LayoutParams(
            minOf(scale(1180), (actualWidth - scale(36)).coerceAtLeast(1)),
            minOf(scale(780), (actualHeight - bottomReserve - scale(36)).coerceAtLeast(1)),
            Gravity.CENTER,
        ).also { it.bottomMargin = bottomReserve })
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        shade.requestFocus()
    }

    private fun toggle(parent: LinearLayout, title: String, initial: Boolean, onChange: (Boolean) -> Unit) {
        val line = row()
        half(line, text(title, 17f, pal.text, false))
        val sw = BoardSwitch(context).apply {
            tint = pal.accent
            checked = initial
            contentDescription = title
            setOnClickListener { toggle(); onChange(checked) }
        }
        line.addView(sw, LinearLayout.LayoutParams(-2, -2))
        line.isClickable = true
        line.setOnClickListener { sw.performClick() }
        add(parent, line, 6, scale(46))
    }

    private fun choices(parent: LinearLayout, title: String, items: List<String>, selected: Int,
                        change: (Int) -> Unit) {
        label(parent, title, 17f, pal.text, true, 8)
        val group = row()
        items.forEachIndexed { i, option ->
            half(group, action(option, i == selected) { change(i) }, if (i == 0) 0 else 8, scale(52))
        }
        add(parent, group, 6)
    }

    private fun showWindows(mode: Config.Mode, title: String) {
        var expandLeft = false
        var expandRight = false
        showModal(title, { e ->
            e.modify { c ->
                val updated = c.withWindows(mode, Config().windows(mode))
                if (mode == Config.Mode.NORMAL) updated.copy(showDelayMs = 0, hideDelayMs = 2_000,
                    releaseInPark = true, corrected = true) else updated
            }
            expandLeft = false; expandRight = false
        }) { body, session, rebuild ->
            val pair = row().apply { gravity = Gravity.TOP }
            var refreshLeft: (() -> Unit)? = null
            var refreshRight: (() -> Unit)? = null
            fun side(isLeft: Boolean): LinearLayout {
                val value = session.draft.windows(mode).let { if (isLeft) it.left else it.right }
                val card = panel()
                val header = row()
                half(header, text(if (isLeft) "左侧窗口" else "右侧窗口", 20f, pal.text, true), weight = 2f)
                val expanded = if (isLeft) expandLeft else expandRight
                half(header, action(if (expanded) "收起" else "调整 ›") {
                    if (isLeft) { expandLeft = !expandLeft; expandRight = false }
                    else { expandRight = !expandRight; expandLeft = false }
                    rebuild()
                }, 8, scale(48))
                add(card, header)
                val picture = Diagram(context, pal, if (isLeft) Diagram.Kind.LEFT else Diagram.Kind.RIGHT)
                picture.window = value
                add(card, picture, 4, scale(120))
                val caption = label(card, summary(value), 16f, pal.textDim, gap = 6)
                val demoStatus = label(card, "仅合成色条演示 · 不读取摄像头", 14f, pal.warn, gap = 6)
                val demoSlot = FrameLayout(context)
                add(card, demoSlot, 4, -2)
                var demo: BlindDemoTexture? = null
                fun currentDemoSettings(): BlindDemoPlayback.Settings {
                    val latest = session.draft.windows(mode).let { if (isLeft) it.left else it.right }
                    return BlindDemoPlayback.Settings(latest, session.draft.corrected)
                }
                add(card, action("播放合成视频演示（非实时）") {
                    stopDemo()
                    demoSlot.removeAllViews()
                    val preview = BlindDemoTexture(context,currentDemoSettings()) { msg -> demoStatus.text = msg }
                    demo = preview; activeDemo = preview
                    demoSlot.addView(preview,FrameLayout.LayoutParams(-1,scale(120)))
                    preview.start()
                }, 6, scale(46))
                fun refresh() {
                    val latest = session.draft.windows(mode).let { if (isLeft) it.left else it.right }
                    caption.text = summary(latest)
                    picture.window = latest
                    if (activeDemo === demo) demo?.configure(currentDemoSettings())
                }
                if (isLeft) refreshLeft = ::refresh else refreshRight = ::refresh
                fun change(update: (Config.Window) -> Config.Window) {
                    session.modify { c ->
                        val w = c.windows(mode)
                        c.withWindows(mode, w.withWindow(isLeft, update(if (isLeft) w.left else w.right)))
                    }
                    refreshLeft?.invoke()
                    refreshRight?.invoke()
                }
                toggle(card, "水平镜像（预览）", value.mirror) { b -> change { it.copy(mirror = b) } }
                if (expanded) {
                    slider(card, "水平", value.x, 0, 100 - value.width, "%", 1, rebuild) { v -> change { it.copy(x = v) } }
                    slider(card, "垂直", value.y, 0, 100 - value.height, "%", 1, rebuild) { v -> change { it.copy(y = v) } }
                    slider(card, "宽度", value.width, 15, 85, "%", 1, rebuild) { v -> change { it.copy(width = v) } }
                    slider(card, "高度", value.height, 15, 85, "%", 1, rebuild) { v -> change { it.copy(height = v) } }
                    slider(card, "横视角", value.yaw, -90, 90, "°", 1, rebuild) { v -> change { it.copy(yaw = v) } }
                    slider(card, "纵视角", value.pitch, -45, 45, "°", 1, rebuild) { v -> change { it.copy(pitch = v) } }
                    slider(card, "缩放", value.zoom, 50, 200, "%", 5, rebuild) { v -> change { it.copy(zoom = v) } }
                    val rotations = listOf(0, 90, 180, 270)
                    choices(card, "旋转", rotations.map { "$it°" }, rotations.indexOf(value.rotation)) {
                        change { w -> w.copy(rotation = rotations[it]) }; rebuild()
                    }
                    // Sync updates the model atomically; render both sides after completing size adjustments.
                    add(card, action("完成调整") {
                        if (isLeft) expandLeft = false else expandRight = false
                        rebuild()
                    }, 8, scale(52))
                }
                return card
            }
            half(pair, side(true))
            half(pair, side(false), 12)
            add(body, pair)
            val options = panel()
            label(options, "联动与显示（仅预览）", 20f, pal.text, true)
            toggle(options, "同步左右窗口尺寸", session.draft.windows(mode).syncSize) { b ->
                session.modify { c -> c.withWindows(mode, c.windows(mode).copy(syncSize = b)) }; rebuild()
            }
            label(options, "转向灯触发：未接通 · 真实补盲关闭")
            if (mode == Config.Mode.NORMAL) {
                slider(options, "延时显示", session.draft.showDelayMs, 0, 3000, " ms", 100, {}) { v ->
                    session.modify { it.copy(showDelayMs = v) }
                }
                slider(options, "熄灯收起", session.draft.hideDelayMs, 0, 5000, " ms", 100, {}) { v ->
                    session.modify { it.copy(hideDelayMs = v) }
                }
                toggle(options, "P 挡释放（预览偏好）", session.draft.releaseInPark) { b ->
                    session.modify { it.copy(releaseInPark = b) }
                }
                choices(options, "默认画面", listOf("矫正画面", "原生画面"), if (session.draft.corrected) 0 else 1) {
                    session.modify { c -> c.copy(corrected = it == 0) }; rebuild()
                }
            }
            label(options, "原厂 360 / 倒车 / 录像优先，不可关闭；示意不读取摄像头。", 15f, pal.warn, gap = 6)
            add(body, options, 10)
        }
    }

    private fun summary(w: Config.Window) =
        "位置 ${w.x}% / ${w.y}%　尺寸 ${w.width}% × ${w.height}%\n视角 ${w.yaw}° / ${w.pitch}°　缩放 ${w.zoom}%　旋转 ${w.rotation}°"

    private fun showVideo() = showModal("视频来源与画质", { e ->
        e.modify { c -> c.copy(source = Config.Source.AUTO, decoder = Config.Decoder.AUTO,
            quality = Config.Quality.BALANCED, standbyOptimize = true) }
    }) { body, session, rebuild ->
        val panel = panel()
        label(panel, "实际视频来源：未核实", 20f, pal.warn, true)
        label(panel, "自动匹配：${BlindFirmwareReader.observe().label}；仅协议候选，未接通。手动选择仅为预览偏好。", gap = 6)
        choices(panel, "视频来源", Config.Source.values().map { it.label }, session.draft.source.ordinal) {
            session.modify { c -> c.copy(source = Config.Source.values()[it]) }; rebuild()
        }
        choices(panel, "视频解码方式", Config.Decoder.values().map { it.label }, session.draft.decoder.ordinal) {
            session.modify { c -> c.copy(decoder = Config.Decoder.values()[it]) }; rebuild()
        }
        choices(panel, "画面精细度", Config.Quality.values().map { it.label }, session.draft.quality.ordinal) {
            session.modify { c -> c.copy(quality = Config.Quality.values()[it]) }; rebuild()
        }
        toggle(panel, "待机性能优化（预览偏好）", session.draft.standbyOptimize) { b ->
            session.modify { it.copy(standbyOptimize = b) }
        }
        add(panel, action("测试当前解码（未接通）"), 8, scale(56))
        label(panel, "不改变原厂推流、不申请 VPN、不启用真实来源或摄像头。", 16f, pal.warn, gap = 8)
        add(body, panel)
    }

    /** Tiny original geometric schematic, never a captured or substitute camera frame. */
    private class Diagram(context: Context, private val pal: Palette, private val kind: Kind) : View(context) {
        enum class Kind { SIDES, LEFT, RIGHT, DISPLAY, SETTINGS }
        var window: Config.Window? = null
            set(value) { field = value; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val unit = minOf(width / 280f, height / 116f)
            if (unit <= 0f) return
            canvas.save()
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(unit, unit)
            p.strokeWidth = 1.6f
            fun rect(x: Float, y: Float, w: Float, h: Float, radius: Float = 6f) {
                val r = RectF(x, y, x + w, y + h)
                p.style = Paint.Style.FILL; p.color = pal.accentSoft
                canvas.drawRoundRect(r, radius, radius, p)
                p.style = Paint.Style.STROKE; p.color = pal.accent
                canvas.drawRoundRect(r, radius, radius, p)
            }
            when (kind) {
                Kind.DISPLAY -> { rect(-78f, -40f, 156f, 80f); rect(-60f, -28f, 120f, 54f); }
                Kind.SETTINGS -> {
                    rect(-78f, -43f, 156f, 86f)
                    for (y in listOf(-24f, 0f, 24f)) {
                        rect(-58f, y - 7f, 22f, 14f, 3f)
                        p.color = pal.accent; canvas.drawLine(-25f, y, 58f, y, p)
                    }
                }
                else -> {
                    rect(-25f, -45f, 50f, 90f, 12f)
                    rect(-17f, -23f, 34f, 49f, 6f)
                    fun wedge(direction: Float) {
                        val path = Path().apply {
                            moveTo(direction * 29f, -21f); lineTo(direction * 115f, -47f)
                            lineTo(direction * 115f, 47f); lineTo(direction * 29f, 21f); close()
                        }
                        p.style = Paint.Style.FILL; p.color = pal.accentSoft; canvas.drawPath(path, p)
                        p.style = Paint.Style.STROKE; p.color = pal.accent; canvas.drawPath(path, p)
                    }
                    if (kind != Kind.RIGHT) wedge(-1f)
                    if (kind != Kind.LEFT) wedge(1f)
                }
            }
            canvas.restore()
            window?.let { w ->
                // Normalized geometry outline over schematic, independent from camera pixels.
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = pal.textDim
                canvas.drawRect(width * w.x / 100f, height * w.y / 100f,
                    width * (w.x + w.width) / 100f, height * (w.y + w.height) / 100f, p)
                p.style = Paint.Style.FILL; p.textSize = (height / 8f).coerceAtMost(18f)
                canvas.drawText("示意 · 非实时", 6f, p.textSize + 4f, p)
            }
        }
    }
}
