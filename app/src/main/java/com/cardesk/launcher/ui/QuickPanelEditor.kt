package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.CtlGlyph
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.QuickActions
import com.cardesk.launcher.core.QuickPanelStore
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 快捷车控面板的**编辑器**（2.0.45，设计稿 v2 的 P1「编辑态」）。
 *
 * ## 为什么是「一页两列」而不是「面板里直接拖」
 *
 * 面板本体只有 876 高，宫格 8 格、胶囊 6 个、信息 9 格全都要在里面拖拽排序，
 * 一按错就改错、也没有地方显示"还能选什么"。所以编辑态做成单独一层：
 * **左边是已选（带顺序号 + ↑↓ + ×）、右边是候选（点 ＋ 加入）**。
 *
 * 这个形态的好处很实际：排序是**精确**的（按一下换一格），
 * 而拖拽在 1920×1080 的车机上经常"拖到一半手指被 Dock 抢走"（第278轮左缘手势就是教训）。
 *
 * ## 三组规则
 *
 * | 组 | 下限 | 上限 | 依据 |
 * | --- | --- | --- | --- |
 * | 车控 | 4 | 8 | 宫格是 4×2，少于 4 个第一排都排不满 |
 * | 胶囊 | 1 | 6 | 一排等分 900 宽，7 个就挤成 128 一个 |
 * | 信息 | 2 | 9 | 3×3；只留 1 项时右栏会空掉一大块 |
 *
 * 下限到了对应按钮就**置灰**（不是点一下弹提示），用户一眼看得出"到头了"。
 *
 * ## 改动立即生效
 *
 * 每次增删/排序都直接写 [QuickPanelStore]，宿主收到 [onChanged] 后重建面板 ——
 * 不做「草稿 + 确认」，因为这个编辑器里的每一次操作都是可逆的（再点一下就回去），
 * 没有"改错了整份丢掉"的风险，加一层确认反而多一次点击。
 */
class QuickPanelEditor(
    context: Context,
    private val pal: Palette,
    private val store: QuickPanelStore,
    /** 打开时落在哪一组：长按胶囊进的就是「快捷胶囊」，长按信息格进的就是「车辆信息」。 */
    startTab: Tab = Tab.CONTROLS,
) : FrameLayout(context) {

    /** 三个编辑对象。 */
    enum class Tab(val title: String) {
        CONTROLS("车控"),
        PILLS("快捷胶囊"),
        INFOS("车辆信息"),
    }

    /** 关闭（完成 / 点空白 / 返回键）。调用方负责摘层。 */
    var onClose: (() -> Unit)? = null

    /** 配置改了一次就通知一次：宿主拿到后重建面板，用户「完成」时看到的即是新配置。 */
    var onChanged: (() -> Unit)? = null

    private var tab: Tab = startTab

    /** tab 内容区容器：切 tab / 增删项都**整块重建**（比增量改动省事且不会残留状态）。 */
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private val tabs = LinkedHashMap<Tab, TextView>()

    private val card: LinearLayout

    init {
        setBackgroundColor(0x99000000.toInt())
        isClickable = true
        setOnClickListener { onClose?.invoke() }

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 2.0.79：底板用弹层调色板的面色（按 dialogOpacity 缩过 alpha），与面板本体 / 其他弹窗同步。
            background = Ui.round(pal.surface, 36f, 1.5f, pal.stroke)
            setPadding(40, 0, 40, 0)
            isClickable = true
            setOnClickListener { /* 吃掉点击，别关掉 */ }
        }
        addView(
            card,
            Ui.frame(CARD_W, CARD_H, Gravity.CENTER),
        )

        buildHeader()
        buildTabs()
        card.addView(body, Ui.linear(LayoutParams.MATCH_PARENT, BODY_H).apply { topMargin = 8 })
        buildFooter()
        renderContent()
        alpha = 0f
        animate().alpha(1f).setDuration(160).start()
    }

    // ------------------------------------------------------------------ 头部

    private fun buildHeader() {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = Ui.text(context, "编辑快捷面板", 36f, pal.text, bold = true)
        row.addView(title, Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f))

        // 「完成」：实心强调色 —— 它是这一层唯一的出口，要一眼看到
        val done = Ui.text(context, "完成", 28f, pal.accentInk, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.round(pal.accent, 999f)
            isClickable = true
            setOnClickListener { onClose?.invoke() }
        }
        row.addView(done, Ui.linear(148, 68))
        card.addView(row, Ui.linear(LayoutParams.MATCH_PARENT, 100).apply { topMargin = 28 })
    }

    private fun buildTabs() {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (t in Tab.entries) {
            val v = Ui.text(context, t.title, 26f, pal.textDim).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    if (tab == t) return@setOnClickListener
                    tab = t
                    renderContent()
                }
            }
            tabs[t] = v
            row.addView(v, Ui.linear(0, 64, 1f).apply { if (t != Tab.entries.last()) rightMargin = 12 })
        }
        card.addView(row, Ui.linear(LayoutParams.MATCH_PARENT, 64).apply { topMargin = 20 })
    }

    private fun paintTabs() {
        for ((t, v) in tabs) {
            val on = t == tab
            v.background = Ui.round(if (on) pal.surfaceStrong else pal.surfaceSoft, 18f, 1.2f, pal.stroke)
            v.setTextColor(if (on) pal.accent else pal.textDim)
        }
    }

    // ------------------------------------------------------------------ 底部

    private fun buildFooter() {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hint = Ui.text(
            context,
            "改完立刻生效。面板上的按键也可以长按，直接进这里。",
            21f,
            pal.textFaint,
        )
        row.addView(hint, Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f))

        val reset = Ui.text(context, "恢复默认", 24f, pal.text).apply {
            gravity = Gravity.CENTER
            background = Ui.round(pal.surfaceSoft, 14f, 1.2f, pal.stroke)
            isClickable = true
            setOnClickListener {
                store.resetAll()
                Logx.event(LogTags.QUICK_PANEL, "面板配置恢复默认", "from" to "editor")
                onChanged?.invoke()
                renderContent()
            }
        }
        row.addView(reset, Ui.linear(180, 64))
        card.addView(row, Ui.linear(LayoutParams.MATCH_PARENT, FOOT_H).apply { topMargin = 8 })
    }

    // ------------------------------------------------------------------ 内容

    private fun renderContent() {
        paintTabs()
        body.removeAllViews()
        val cols = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(cols, Ui.linear(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val selected = when (tab) {
            Tab.CONTROLS -> store.controls
            Tab.PILLS -> store.pills
            Tab.INFOS -> store.infos.map { it.id }
        }
        val max = when (tab) {
            Tab.CONTROLS -> QuickPanelStore.MAX_CONTROLS
            Tab.PILLS -> QuickPanelStore.MAX_PILLS
            Tab.INFOS -> QuickPanelStore.MAX_INFOS
        }
        val min = when (tab) {
            Tab.CONTROLS -> QuickPanelStore.MIN_CONTROLS
            Tab.PILLS -> PILL_MIN
            Tab.INFOS -> QuickPanelStore.MIN_INFOS
        }

        cols.addView(
            buildPickedColumn(selected, max, min),
            Ui.linear(0, LayoutParams.MATCH_PARENT, 1f),
        )
        cols.addView(
            buildCandidateColumn(selected, max),
            Ui.linear(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = 40 },
        )
    }

    /** 左列：已选（顺序号 + ↑↓ + ×）。 */
    private fun buildPickedColumn(selected: List<String>, max: Int, min: Int): LinearLayout {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            Ui.text(context, "已选 ${selected.size} / $max", 24f, pal.text, bold = true),
            Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        head.addView(
            Ui.text(context, if (selected.size <= min) "已到下限" else "↑↓ 调顺序", 20f, pal.textFaint),
            Ui.linear(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        col.addView(head, Ui.linear(LayoutParams.MATCH_PARENT, 48))

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, Ui.linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        col.addView(scroll, Ui.linear(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = 12 })

        selected.forEachIndexed { index, id ->
            list.addView(
                pickedRow(id, index, selected.size, min),
                Ui.linear(LayoutParams.MATCH_PARENT, ROW_H).apply { topMargin = 10 },
            )
        }
        return col
    }

    private fun pickedRow(id: String, index: Int, total: Int, min: Int): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.surfaceSoft, 18f, 1f, pal.stroke)
            setPadding(16, 0, 12, 0)
        }
        // 顺序号：面板上的排列顺序就是这一列从上到下的顺序
        row.addView(
            Ui.text(context, "${index + 1}", 22f, pal.textFaint, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(pal.surfaceStrong, 999f)
            },
            Ui.linear(40, 40).apply { rightMargin = 14 },
        )
        if (tab != Tab.INFOS) addIcon(row, glyphForTab(id))
        row.addView(
            Ui.text(context, labelWithUnit(id), 24f, pal.text),
            Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 14 },
        )

        // ↑ ↓：直接换位置
        row.addView(smallButton("↑", index > 0) { move(index, -1) }, Ui.linear(56, 56))
        row.addView(smallButton("↓", index < total - 1) { move(index, +1) }, Ui.linear(56, 56).apply { leftMargin = 8 })
        row.addView(
            smallButton("×", total > min, danger = true) { remove(id) },
            Ui.linear(56, 56).apply { leftMargin = 8 },
        )
        return row
    }

    /** 右列：候选（点 ＋ 加入）。 */
    private fun buildCandidateColumn(selected: List<String>, max: Int): LinearLayout {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val full = selected.size >= max
        col.addView(
            Ui.text(
                context,
                if (full) "已满 $max 个，先移除一个" else "点 ＋ 加入",
                24f,
                if (full) pal.warn else pal.textDim,
                bold = true,
            ),
            Ui.linear(LayoutParams.MATCH_PARENT, 48),
        )

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, Ui.linear(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        col.addView(scroll, Ui.linear(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = 12 })

        when (tab) {
            Tab.CONTROLS -> {
                var lastCategory: SceneQuickControls.Category? = null
                for (def in SceneQuickControls.ALL) {
                    if (def.id in selected) continue
                    if (def.category != lastCategory) {
                        lastCategory = def.category
                        list.addView(
                            Ui.text(context, def.category.title, 20f, pal.textFaint, bold = true),
                            Ui.linear(LayoutParams.MATCH_PARENT, 40).apply { topMargin = 10 },
                        )
                    }
                    list.addView(candidateRow(def.id, def.label, full), Ui.linear(LayoutParams.MATCH_PARENT, ROW_H).apply { topMargin = 8 })
                }
            }
            Tab.PILLS -> {
                // 胶囊候选 = 车控开关 + 自动任务里的全部执行动作（2.0.79）。
                var lastCategory: SceneQuickControls.Category? = null
                for (def in SceneQuickControls.ALL) {
                    if (def.id in selected) continue
                    if (def.category != lastCategory) {
                        lastCategory = def.category
                        list.addView(
                            Ui.text(context, def.category.title, 20f, pal.textFaint, bold = true),
                            Ui.linear(LayoutParams.MATCH_PARENT, 40).apply { topMargin = 10 },
                        )
                    }
                    list.addView(candidateRow(def.id, def.label, full), Ui.linear(LayoutParams.MATCH_PARENT, ROW_H).apply { topMargin = 8 })
                }
                for (cat in QuickActions.CATEGORY_ORDER) {
                    val defs = QuickActions.ALL.filter { it.category == cat && it.id !in selected }
                    if (defs.isEmpty()) continue
                    list.addView(
                        Ui.text(context, "自动任务 · $cat", 20f, pal.textFaint, bold = true),
                        Ui.linear(LayoutParams.MATCH_PARENT, 40).apply { topMargin = 10 },
                    )
                    for (def in defs) {
                        list.addView(
                            candidateRow(def.id, def.editorLabel, full),
                            Ui.linear(LayoutParams.MATCH_PARENT, ROW_H).apply { topMargin = 8 },
                        )
                    }
                }
            }
            Tab.INFOS -> {
                for (spec in QuickPanelStore.ALL_INFOS) {
                    if (spec.id in selected) continue
                    val label = if (spec.unit.isEmpty()) spec.label else "${spec.label}（${spec.unit}）"
                    list.addView(candidateRow(spec.id, label, full), Ui.linear(LayoutParams.MATCH_PARENT, ROW_H).apply { topMargin = 8 })
                }
            }
        }
        return col
    }

    private fun candidateRow(id: String, label: String, full: Boolean): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.surfaceSoft, 18f, 1f, pal.stroke)
            setPadding(16, 0, 12, 0)
            alpha = if (full) 0.45f else 1f
        }
        if (tab != Tab.INFOS) addIcon(row, glyphForTab(id))
        row.addView(
            Ui.text(context, label, 24f, pal.text),
            Ui.linear(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = 14 },
        )
        row.addView(
            smallButton("＋", !full) { add(id) },
            Ui.linear(56, 56),
        )
        return row
    }

    // ------------------------------------------------------------------ 操作

    private fun add(id: String) {
        val (list, max) = current()
        if (list.size >= max) return
        setCurrent(list + id)
        Logx.event(LogTags.QUICK_PANEL, "面板编辑：加入", "tab" to tab.title, "id" to id, "n" to (list.size + 1))
    }

    private fun remove(id: String) {
        val (list, _) = current()
        val min = when (tab) {
            Tab.CONTROLS -> QuickPanelStore.MIN_CONTROLS
            Tab.PILLS -> PILL_MIN
            Tab.INFOS -> QuickPanelStore.MIN_INFOS
        }
        if (list.size <= min) return
        setCurrent(list - id)
        Logx.event(LogTags.QUICK_PANEL, "面板编辑：移除", "tab" to tab.title, "id" to id, "n" to (list.size - 1))
    }

    private fun move(index: Int, delta: Int) {
        val (list, _) = current()
        val to = index + delta
        if (index !in list.indices || to !in list.indices) return
        val out = list.toMutableList()
        val tmp = out[index]
        out[index] = out[to]
        out[to] = tmp
        setCurrent(out)
        Logx.event(LogTags.QUICK_PANEL, "面板编辑：排序", "tab" to tab.title, "from" to index, "to" to to)
    }

    /** 当前 tab 对应的「id 列表 + 上限」。 */
    private fun current(): Pair<List<String>, Int> = when (tab) {
        Tab.CONTROLS -> store.controls to QuickPanelStore.MAX_CONTROLS
        Tab.PILLS -> store.pills to QuickPanelStore.MAX_PILLS
        Tab.INFOS -> store.infos.map { it.id } to QuickPanelStore.MAX_INFOS
    }

    private fun setCurrent(list: List<String>) {
        when (tab) {
            Tab.CONTROLS -> store.controls = list
            Tab.PILLS -> store.pills = list
            Tab.INFOS -> store.infos = list.mapNotNull { QuickPanelStore.InfoSpec.of(it) }
        }
        onChanged?.invoke()
        renderContent()
    }

    // ------------------------------------------------------------------ 小组件

    private fun addIcon(row: LinearLayout, glyph: CtlGlyph) {
        row.addView(GlyphBadge(context, glyph, pal), Ui.linear(44, 44))
    }

    private fun smallButton(text: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit): TextView =
        Ui.text(
            context,
            text,
            24f,
            when {
                !enabled -> pal.textFaint
                danger -> pal.danger
                else -> pal.text
            },
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            background = Ui.round(pal.surfaceStrong, 14f, 1f, pal.stroke)
            alpha = if (enabled) 1f else 0.35f
            isClickable = enabled
            setOnClickListener { if (enabled) onClick() }
        }

    /** 一行文字（tab / 名称）的 label 取值：车控取清单名，自动任务取带目标值的说明。 */
    private fun labelWithUnit(id: String): String {
        QuickActions.defOf(id)?.let { return it.editorLabel }
        SceneQuickControls.defOf(id)?.let { return it.label }
        val spec = QuickPanelStore.InfoSpec.of(id) ?: return id
        return if (spec.unit.isEmpty()) spec.label else "${spec.label}（${spec.unit}）"
    }

    /** 图标：车控走清单字形（没有就按分类兜底），信息没有字形时用中性的信息图标。 */
    private fun glyphForTab(id: String): CtlGlyph =
        if (tab == Tab.INFOS) CtlGlyph.BATTERY else panelGlyphFor(id)

    /** 行内的矢量图标（不烘位图：编辑器每行一张，直接画更省内存）。 */
    private class GlyphBadge(context: Context, private val glyph: CtlGlyph, private val pal: Palette) :
        View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = pal.textDim
        }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height) * 0.86f
            paint.strokeWidth = (size * 0.082f).coerceAtLeast(1.6f)
            CarIcons.draw(canvas, glyph, width / 2f, height / 2f, size, paint)
        }
    }

    companion object {
        /** 编辑器卡片尺寸（设计坐标 1920×1080）：留 60 的上下边距。 */
        private const val CARD_W = 1560
        private const val CARD_H = 940

        /** 头 100 + 间距 28 + tab 64 + 间距 20 + 内容 + 底 88 ≈ 940。 */
        private const val BODY_H = 600
        private const val FOOT_H = 88

        /** 一行的高度（含 10 的间距前的净高）。 */
        private const val ROW_H = 80

        /** 胶囊下限：全删光会回落默认 6 个，等于「删了没用」，所以留 1 个。 */
        private const val PILL_MIN = 1
    }
}
