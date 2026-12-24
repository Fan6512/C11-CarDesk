package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.AllApps
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec

/**
 * 「所有应用」抽屉（2.0.18）。
 *
 * ## 为什么要有
 *
 * 用户不用 Dock，桌面上只摆了 4 个快捷应用。想临时开个别的应用（比如设置、
 * 音乐、某个车友装的 App）就没地方点了 —— 进系统应用列表要绕好几步。
 * 这里在快捷应用卡右上角放一个小入口，点开就是**自己装的应用**。
 *
 * ## 两个模式
 *
 * - [Mode.LAUNCH]：网格，点图标直接启动；
 * - [Mode.MANAGE]：行列表，列出**全部**（含系统）应用，点一行切换「显示 / 隐藏」，
 *   隐藏的写进白名单之外 —— 车机系统应用太多，默认不进网格，要哪个自己放出来。
 *
 * 图标在**后台线程**逐个加载（`getApplicationIcon` 对未装完的包会有磁盘 IO），
 * 主线程只负责铺 View。
 */
class AllAppsOverlay(context: Context) : FrameLayout(context) {

    enum class Mode { LAUNCH, MANAGE }

    companion object {
        private const val PANEL_W = 1100
        private const val PANEL_MAX_H = 880
        private const val GRID_H = 600
        private const val COLS = 4
        private const val CELL_H = 148
        private const val ICON = 72
        private const val ROW_H = 88
        private const val TITLE_TEXT = 22f
        private const val CELL_TEXT = 17f
        private const val ROW_TEXT = 19f
        private const val META_TEXT = 15f
        private const val STATUS_TEXT = 16f
        private const val BUTTON_TEXT = 18f

        private val PANEL_BG = 0xEB161E2C.toInt()
        private val PANEL_STROKE = 0x29FFFFFF.toInt()
        private val HEADER_COLOR = 0xFF61E6EEFA.toInt()
        private val ITEM_COLOR = 0xFFEEF3FA.toInt()
        private val META_COLOR = 0xFF9AA7B8.toInt()
        private val ACCENT = 0xFF17BEBB.toInt()
        private val DANGER = 0xFFEB161E.toInt()
        private val ROW_BG = 0x14FFFFFF.toInt()
    }

    /** 点了某个应用（启动模式）。 */
    var onLaunch: ((String) -> Unit)? = null

    /** 白名单变了（管理模式）。 */
    var onAllowChanged: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val panel = LinearLayout(context)
    private val statusText = Ui.text(context, "", STATUS_TEXT, META_COLOR)
    private val content = LinearLayout(context)
    private val manageButton = Ui.text(context, "管理系统应用", BUTTON_TEXT, ACCENT)
    private val titleText = Ui.text(context, "所有应用", TITLE_TEXT, HEADER_COLOR, bold = true)

    private var opened = false
    private var loading = false
    private var mode = Mode.LAUNCH
    private var entries: List<AllApps.Entry> = emptyList()
    private val icons = HashMap<String, Bitmap>()

    init {
        val scrim = View(context)
        scrim.setBackgroundColor(0x00000000)
        scrim.isClickable = true
        Motion.press(scrim)
        scrim.setOnClickListener { hide() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(26, 20, 26, 18)
        panel.background = Ui.round(PANEL_BG, 26f, 1f, PANEL_STROKE)
        panel.isClickable = true
        addView(panel, LayoutParams(PANEL_W, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 标题行：左标题 + 右「管理系统应用 / 完成」
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(titleText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        manageButton.gravity = Gravity.CENTER
        manageButton.background = Ui.round(0x22FFFFFF, 14f, 1f, 0x33FFFFFF)
        manageButton.setPadding(22, 8, 22, 8)
        manageButton.isClickable = true
        Motion.press(manageButton)
        manageButton.setOnClickListener {
            mode = if (mode == Mode.LAUNCH) Mode.MANAGE else Mode.LAUNCH
            render()
        }
        headerRow.addView(manageButton, LinearLayout.LayoutParams(-2, 46))
        panel.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, -2))

        statusText.setPadding(4, 8, 0, 10)
        panel.addView(statusText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, -2))

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, GRID_H))
        content.orientation = LinearLayout.VERTICAL
        scroll.addView(content, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, -2))

        val footer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        footer.addView(
            button("刷新", ACCENT) { load() },
            LinearLayout.LayoutParams(0, 56, 1f).apply { rightMargin = 12 },
        )
        footer.addView(
            button("关闭", DANGER) { hide() },
            LinearLayout.LayoutParams(0, 56, 1f),
        )
        footer.setPadding(0, 14, 0, 0)
        panel.addView(footer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, -2))

        visibility = View.GONE
    }

    private fun button(label: String, color: Int, onClick: () -> Unit): TextView {
        val tv = Ui.text(context, label, BUTTON_TEXT, color)
        tv.gravity = Gravity.CENTER
        tv.background = Ui.round(0x22FFFFFF, 14f, 1f, 0x33FFFFFF)
        tv.isClickable = true
        Motion.press(tv)
        tv.setOnClickListener { onClick() }
        return tv
    }

    val isOpen: Boolean get() = opened

    /** 打开抽屉（每次都重新查一次应用列表，装/卸了应用立刻可见）。 */
    fun show(mode: Mode = Mode.LAUNCH) {
        this.mode = mode
        opened = true
        visibility = View.VISIBLE
        Motion.enterSheet(panel, null)
        load()
        Logx.event(LogTags.SETTING, "所有应用：打开抽屉", "mode" to mode.name)
    }

    fun hide() {
        if (!opened) return
        opened = false
        panel.animate().cancel()
        panel.animate().withEndAction(null)
        panel.animate()
            .alpha(0f)
            .scaleX(MotionSpec.SHEET_ENTER_SCALE)
            .scaleY(MotionSpec.SHEET_ENTER_SCALE)
            .translationY(MotionSpec.SHEET_SLIDE_PX)
            .setDuration(MotionSpec.SHEET_EXIT_DURATION)
            .setInterpolator(Motion.EMPHASIS)
            .withEndAction {
                panel.animate().withEndAction(null)
                visibility = View.GONE
                panel.alpha = 1f
                panel.scaleX = 1f
                panel.scaleY = 1f
                panel.translationY = 0f
            }
            .start()
    }

    /** 后台查列表 + 解图标，主线程铺。 */
    private fun load() {
        if (loading) return
        loading = true
        statusText.text = "正在读取应用…"
        content.removeAllViews()
        val ctx = context.applicationContext
        Thread {
            val all = AllApps.queryAll(ctx)
            // 只给**这次要显示的**解图标：管理模式要全部，启动模式只要可见的。
            val prefs = Prefs(ctx)
            val allow = prefs.allAppsAllowSet()
            val target = if (mode == Mode.MANAGE) all else AllApps.visible(all, allow)
            val map = HashMap<String, Bitmap>(target.size)
            val pm = ctx.packageManager
            for (e in target) {
                val cached = icons[e.pkg]
                if (cached != null && !cached.isRecycled) {
                    map[e.pkg] = cached
                    continue
                }
                val bmp = runCatching {
                    drawableToBitmap(pm.getApplicationIcon(e.pkg), ICON)
                }.getOrNull()
                if (bmp != null) {
                    map[e.pkg] = bmp
                    icons[e.pkg] = bmp
                }
            }
            main.post {
                loading = false
                entries = all
                if (!opened) return@post
                renderWith(all, map, allow)
            }
        }.start()
    }

    private fun render() {
        val allow = Prefs(context).allAppsAllowSet()
        renderWith(entries, icons, allow)
    }

    private fun renderWith(all: List<AllApps.Entry>, iconMap: Map<String, Bitmap>, allow: Set<String>) {
        content.removeAllViews()
        val prefs = Prefs(context)
        manageButton.text = if (mode == Mode.LAUNCH) "管理系统应用" else "完成"
        if (mode == Mode.MANAGE) {
            titleText.text = "管理系统应用"
            statusText.text = "共 ${all.size} 个应用 · 勾选后才会出现在「所有应用」里（共 ${allow.size} 个）"
            renderRows(all, iconMap, allow, prefs)
        } else {
            titleText.text = "所有应用"
            val shown = AllApps.visible(all, allow)
            val hiddenCount = all.size - shown.size
            statusText.text = if (hiddenCount > 0) {
                "共 ${shown.size} 个 · 已隐藏 $hiddenCount 个系统应用（点右上角管理）"
            } else {
                "共 ${shown.size} 个应用"
            }
            renderGrid(shown, iconMap)
        }
    }

    private fun renderGrid(list: List<AllApps.Entry>, iconMap: Map<String, Bitmap>) {
        if (list.isEmpty()) {
            content.addView(
                Ui.text(context, "没有可启动的应用", META_TEXT, META_COLOR).apply { setPadding(6, 8, 0, 0) },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, -2),
            )
            return
        }
        var index = 0
        while (index < list.size) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until COLS) {
                val e = list.getOrNull(index) ?: break
                index++
                row.addView(cell(e, iconMap[e.pkg]), LinearLayout.LayoutParams(0, CELL_H, 1f))
            }
            content.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, CELL_H))
        }
    }

    private fun cell(e: AllApps.Entry, icon: Bitmap?): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            setPadding(6, 12, 6, 10)
            background = Ui.round(0x0CFFFFFF, 16f)
        }
        Motion.press(box)
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (icon != null) setImageBitmap(icon) else setBackgroundColor(0x22FFFFFF)
        }
        box.addView(iv, LinearLayout.LayoutParams(ICON, ICON))
        val name = Ui.text(context, e.label, CELL_TEXT, ITEM_COLOR)
        name.gravity = Gravity.CENTER
        name.maxLines = 1
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        name.setPadding(2, 8, 2, 0)
        box.addView(name, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, -2))
        box.setOnClickListener {
            Logx.event(LogTags.SETTING, "所有应用：启动", "pkg" to e.pkg, "label" to e.label)
            hide()
            onLaunch?.invoke(e.pkg)
        }
        return box
    }

    private fun renderRows(
        all: List<AllApps.Entry>,
        iconMap: Map<String, Bitmap>,
        allow: Set<String>,
        prefs: Prefs,
    ) {
        for (e in all) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(10, 6, 10, 6)
                background = Ui.round(ROW_BG, 12f)
                isClickable = true
            }
            Motion.press(row)
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                iconMap[e.pkg]?.let { setImageBitmap(it) } ?: setBackgroundColor(0x22FFFFFF)
            }
            row.addView(iv, LinearLayout.LayoutParams(52, 52).apply { rightMargin = 14 })

            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(Ui.text(context, e.label, ROW_TEXT, ITEM_COLOR), LinearLayout.LayoutParams(-1, -2))
            textCol.addView(
                Ui.text(context, e.pkg + if (e.isSystem) "  ·  系统" else "", META_TEXT, META_COLOR),
                LinearLayout.LayoutParams(-1, -2),
            )
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))

            val shown = !e.isSystem || e.pkg in allow
            val chip = Ui.text(
                context,
                if (shown) "显示中" else "已隐藏",
                META_TEXT,
                if (shown) ACCENT else META_COLOR,
            )
            chip.gravity = Gravity.CENTER
            chip.setPadding(16, 6, 16, 6)
            chip.background = Ui.round(
                if (shown) 0x2217BEBB else 0x14FFFFFF,
                12f,
                1f,
                if (shown) 0x6617BEBB else 0x22FFFFFF,
            )
            row.addView(chip, LinearLayout.LayoutParams(-2, -2))

            row.setOnClickListener {
                // 非系统应用本来就会显示，这里只允许系统应用进出白名单。
                if (!e.isSystem) {
                    Logx.event(LogTags.SETTING, "所有应用：用户应用不可隐藏", "pkg" to e.pkg)
                    return@setOnClickListener
                }
                val next = allow.toMutableSet()
                val on = e.pkg !in next
                if (on) next.add(e.pkg) else next.remove(e.pkg)
                prefs.setAllAppsAllow(next)
                Logx.event(LogTags.SETTING, "所有应用：切换显示", "pkg" to e.pkg, "show" to on)
                onAllowChanged?.invoke()
                render()
            }
            content.addView(
                row,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ROW_H).apply { bottomMargin = 6 },
            )
        }
    }

    /** Drawable → 固定边长的 Bitmap（车机图标多是 192px 的 PNG，直接缩到 [size]）。 */
    private fun drawableToBitmap(d: Drawable?, size: Int): Bitmap? {
        if (d == null) return null
        if (d is BitmapDrawable) {
            val src = d.bitmap ?: return null
            return Bitmap.createScaledBitmap(src, size, size, true)
        }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        return bmp
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!opened) return
        val maxH = minOf(PANEL_MAX_H, height - 60)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(PANEL_W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST),
        )
        panel.layout(
            (width - PANEL_W) / 2,
            (height - panel.measuredHeight) / 2,
            (width + PANEL_W) / 2,
            (height + panel.measuredHeight) / 2,
        )
    }
}
