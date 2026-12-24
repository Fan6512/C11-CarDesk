package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.DockQuickApps
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.pressFeedback

/**
 * 「自定义快捷车控」编辑面板（2.0.20 起同时管桌面卡片与 Dock 槽位）。
 *
 * 双栏一页式：
 * - 左栏：**桌面卡片槽位**（1~4，可 ↑ / ↓ 排序、移除、恢复默认）
 *         + **DOCK 栏槽位**（[DockQuickApps.SLOTS] 个，可清空）；
 * - 右栏：按分类展示全部 [SceneQuickControls.ALL]（46 项）已打通的一键车控，
 *         顶部有「加入卡片 / 加入 DOCK」的目标准换，点一下就加到当前目标里。
 *
 * ## 为什么 DOM 那两个槽位也放这张弹窗里
 *
 * 用户的诉求是「这些键要能摆到桌面**和** Dock 栏」，两处用的又是同一份清单。
 * 分成两个弹窗只会让同一项在两处出现两套开关状态；合成一张，目标只是一个开关，
 * 数据仍然各存各的（卡片走 `scene_quick_controls_v1`，Dock 走 `dock_quick_apps`）。
 *
 * Dock 槽位原本还能放**应用**（`dock_quick_apps` 里存的就是包名）。这里只做加法：
 * 车控项存成 `ctl:<车控ID>`，应用项原样保留 —— 本弹窗只负责「把某一格换成车控」或
 * 「清空某一格」，选应用仍走 Dock 原来的应用选择器。
 */
class SceneQuickControlsDialog(
    context: Context,
    pal: Palette,
    private val store: SceneQuickControls.Store,
    private val dockStore: DockQuickApps.Store,
) : DialogSheet(context, pal, 1480, 820, "自定义快捷车控", 220, 130) {

    /** 卡片槽位变了（桌面卡片立刻重画）。 */
    var onChanged: ((List<String>) -> Unit)? = null

    /** Dock 槽位变了（Dock 两颗键立刻重绑）。 */
    var onDockChanged: ((List<String>) -> Unit)? = null

    private var slots: List<String> = SceneQuickControls.normalize(store.load())
    private var dockSlots: List<String> = DockQuickApps.pad(dockStore.load())

    /** 右栏当前写入目标：false = 桌面卡片，true = Dock 栏。 */
    private var targetDock = false

    private val leftHeader: TextView = Ui.text(context, "", 20f, pal.text, bold = true)
    private val leftList: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val dockHeader: TextView = Ui.text(context, "", 17f, pal.text, bold = true)
    private val dockList: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val rightHeader: TextView = Ui.text(context, "", 20f, pal.text, bold = true)
    private val rightList: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val resetButton: TextView = chip("恢复默认", sizePx = 19f, onClick = { resetDefault() })
    private val targetSeg: LinearLayout = segmented(
        listOf("加入卡片" to true, "加入 DOCK" to false),
        sizePx = 18f,
    ) { index -> selectTarget(index == 1) }

    private val leftX = 40
    private val leftW = 540
    private val colTop = 144
    private val rightX = 40 + 540 + 48
    private val rightW = 1480 - (40 + 540 + 48) - 40

    init {
        addTitle()
        addClose()

        place(
            Ui.text(
                context,
                "自定义 ${SceneQuickControls.MIN_SLOTS}~${SceneQuickControls.MAX_SLOTS} 个一键车控显示在桌面「快捷车控」卡片中；" +
                    "DOCK 栏另有 ${DockQuickApps.SLOTS} 个槽位（应用 / 车控都能放）。左侧排序 / 移除，右侧点一下即加入当前目标。",
                19f,
                pal.textFaint,
            ),
            40,
            92,
            panelWidth - 80,
            30,
        )

        // —— 左栏：卡片槽位 + DOCK 槽位 ——
        //
        // 2.0.21 起 DOCK 槽位从 2 扩到 6，左栏高度不够了（4 张卡片 + 6 行 DOCK ≈ 780px，
        // 面板可用只有 ~556px）。两段一起塞进一个 ScrollView：上段卡片、下段 DOCK，
        // 拖不动的时候整体滚，不再为了塞下 6 行去压字号。
        val leftColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(leftHeader, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 30))
            addView(
                leftList,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = 4 },
            )
            addView(
                dockHeader,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 28)
                    .apply { topMargin = 14 },
            )
            addView(
                dockList,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = 4 },
            )
        }
        val leftScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = ScrollView.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = true
            addView(
                leftColumn,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        place(leftScroll, leftX, colTop, leftW, panelHeight - colTop - 120)
        place(resetButton, leftX, panelHeight - 100, 168, 50)

        // 中间分隔竖线
        val divider: View = View(context).apply { setBackgroundColor(Skin.NAV_STROKE) }
        place(divider, leftX + leftW + 24, colTop, 1, panelHeight - colTop - 40)

        // —— 右栏：全部车控清单 ——
        place(rightHeader, rightX, colTop, rightW - 360, 32)
        place(targetSeg, rightX + rightW - 340, colTop - 4, 340, 44)
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = ScrollView.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                rightList,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        place(scroll, rightX, colTop + 50, rightW, panelHeight - colTop - 90)

        render()
    }

    /** 切换「右侧清单点一下加到哪」：false = 桌面卡片，true = DOCK 栏（分段控件与测试共用）。 */
    fun selectTarget(dock: Boolean) {
        if (targetDock == dock) return
        targetDock = dock
        render()
    }

    // ------------------------------------------------------------------ 变更

    /** 点清单里的一项：加到当前目标，或从当前目标里移除。 */
    fun toggleControl(id: String) {
        if (targetDock) {
            toggleDock(id)
        } else {
            if (id in slots) {
                if (slots.size <= SceneQuickControls.MIN_SLOTS) {
                    Toast.makeText(context, "快捷车控至少保留 ${SceneQuickControls.MIN_SLOTS} 项", Toast.LENGTH_SHORT).show()
                    return
                }
                applySlots(SceneQuickControls.remove(slots, id), "移除", id)
            } else {
                if (slots.size >= SceneQuickControls.MAX_SLOTS) {
                    Toast.makeText(
                        context,
                        "卡片最多 ${SceneQuickControls.MAX_SLOTS} 个车控，请先移除一个（DOCK 还有 ${DockQuickApps.SLOTS} 个槽位）",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return
                }
                applySlots(SceneQuickControls.add(slots, id), "添加", id)
            }
        }
    }

    fun moveSlot(from: Int, to: Int) {
        if (to !in slots.indices || from == to) return
        applySlots(SceneQuickControls.swap(slots, from, to), "排序", "$from->$to")
    }

    /** 把某个 Dock 槽位换成车控项 / 清空（点同一项两次 = 加进来又拿走）。 */
    private fun toggleDock(id: String) {
        val hit = dockSlots.indexOfFirst { DockQuickApps.ctlId(it) == id }
        if (hit >= 0) {
            clearDockSlot(hit)
            return
        }
        val padded = DockQuickApps.pad(dockSlots).toMutableList()
        val index = padded.indexOfFirst { it.isEmpty() }
        if (index < 0) {
            Toast.makeText(
                context,
                "DOCK 槽位已满，先在左侧清空一个",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        padded[index] = DockQuickApps.ctlValue(id)
        applyDock(padded, "添加", "$index:$id")
    }

    fun clearDockSlot(index: Int) {
        if (index !in 0 until DockQuickApps.SLOTS) return
        val padded = DockQuickApps.pad(dockSlots).toMutableList()
        if (padded[index].isEmpty()) return
        padded[index] = ""
        applyDock(padded, "清空", "$index")
    }

    private fun resetDefault() {
        store.resetDefault()
        slots = SceneQuickControls.DEFAULT_SLOTS
        Logx.event(LogTags.SETTING, "快捷车控恢复默认", "slots" to slots.joinToString(","))
        onChanged?.invoke(slots)
        render()
    }

    private fun applySlots(next: List<String>, action: String, detail: String) {
        slots = SceneQuickControls.normalize(next)
        store.save(slots)
        Logx.event(
            LogTags.SETTING,
            "桌面快捷车控变更",
            "action" to action,
            "detail" to detail,
            "slots" to slots.joinToString(","),
        )
        onChanged?.invoke(slots)
        render()
    }

    private fun applyDock(next: List<String>, action: String, detail: String) {
        dockSlots = DockQuickApps.pad(next)
        dockStore.save(dockSlots)
        Logx.event(
            LogTags.SETTING,
            "DOCK 快捷车控变更",
            "action" to action,
            "detail" to detail,
            "slots" to dockSlots.joinToString(","),
        )
        onDockChanged?.invoke(dockSlots)
        render()
    }

    // ------------------------------------------------------------------ 绘制

    private fun render() {
        leftHeader.text = "桌面卡片槽位（已选 ${slots.size}/${SceneQuickControls.MAX_SLOTS}）"
        dockHeader.text = "DOCK 栏槽位（${dockSlots.count { it.isNotEmpty() }}/${DockQuickApps.SLOTS}）"
        rightHeader.text = "全部可用一键车控（${SceneQuickControls.ALL.size} 项）"
        updateTargetSeg()
        renderLeftSlots()
        renderDockSlots()
        renderCatalog()
    }

    private fun updateTargetSeg() {
        // 分段控件是一次性构建的，选中态得自己改：这里按目标重设每颗胶囊的背景与字色。
        for (i in 0 until targetSeg.childCount) {
            val item = targetSeg.getChildAt(i) as? TextView ?: continue
            val selected = if (i == 0) !targetDock else targetDock
            item.setTextColor(if (selected) pal.accentInk else pal.textDim)
            item.typeface = if (selected) {
                android.graphics.Typeface.DEFAULT_BOLD
            } else {
                android.graphics.Typeface.DEFAULT
            }
            item.background = if (selected) Ui.round(pal.accent, Shape.PILL) else null
        }
    }

    private fun renderLeftSlots() {
        leftList.removeAllViews()
        slots.forEachIndexed { index, id ->
            val def = SceneQuickControls.defOf(id) ?: return@forEachIndexed
            val row = FrameLayout(context).apply {
                background = Ui.round(pal.surfaceSoft, 18f, 1f, Skin.NAV_STROKE)

                val badge = Ui.text(context, "${index + 1}", 19f, pal.accentInk, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(pal.accent, 14f)
                }
                addView(
                    badge,
                    FrameLayout.LayoutParams(36, 36, Gravity.CENTER_VERTICAL or Gravity.START).apply {
                        leftMargin = 16
                    },
                )

                addView(
                    Ui.text(context, def.label, 21f, pal.text, bold = true).apply { maxLines = 1 },
                    FrameLayout.LayoutParams(-1, 28, Gravity.TOP or Gravity.START).apply {
                        leftMargin = 66
                        topMargin = 12
                        rightMargin = 250
                    },
                )
                addView(
                    Ui.text(context, "${def.category.title} · ${def.description}", 14f, pal.textFaint).apply {
                        maxLines = 1
                    },
                    FrameLayout.LayoutParams(-1, 22, Gravity.TOP or Gravity.START).apply {
                        leftMargin = 66
                        topMargin = 42
                        rightMargin = 250
                    },
                )

                if (index > 0) {
                    addView(
                        chip("↑", sizePx = 20f, onClick = { moveSlot(index, index - 1) }),
                        FrameLayout.LayoutParams(50, 44, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 176
                        },
                    )
                }
                if (index < slots.size - 1) {
                    addView(
                        chip("↓", sizePx = 20f, onClick = { moveSlot(index, index + 1) }),
                        FrameLayout.LayoutParams(50, 44, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 118
                        },
                    )
                }
                if (slots.size > SceneQuickControls.MIN_SLOTS) {
                    addView(
                        chip("移除", sizePx = 17f, onClick = { applySlots(SceneQuickControls.remove(slots, id), "移除", id) }),
                        FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 44, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 12
                        },
                    )
                }
            }
            leftList.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 74).apply {
                    bottomMargin = 8
                },
            )
        }
    }

    private fun renderDockSlots() {
        dockList.removeAllViews()
        dockSlots.forEachIndexed { index, value ->
            val def = DockQuickApps.ctlDef(value)
            val appLabel = if (value.isNotEmpty() && def == null) appLabelOf(value) else ""
            val title = when {
                def != null -> def.label
                value.isNotEmpty() -> appLabel
                else -> "空槽位（点右侧清单的「加入 DOCK」填进来）"
            }
            val sub = when {
                def != null -> "车控 · ${def.category.title}"
                value.isNotEmpty() -> "应用"
                else -> ""
            }
            val row = FrameLayout(context).apply {
                background = Ui.round(pal.surfaceSoft, 16f, 1f, Skin.NAV_STROKE)

                val badge = Ui.text(context, "${index + 1}", 17f, pal.textDim, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(pal.surfaceStrong, 12f)
                }
                addView(
                    badge,
                    FrameLayout.LayoutParams(32, 32, Gravity.CENTER_VERTICAL or Gravity.START).apply {
                        leftMargin = 14
                    },
                )
                addView(
                    Ui.text(context, title, 18f, pal.text, bold = true).apply { maxLines = 1 },
                    FrameLayout.LayoutParams(-1, 26, Gravity.TOP or Gravity.START).apply {
                        leftMargin = 58
                        topMargin = 8
                        rightMargin = 100
                    },
                )
                if (sub.isNotEmpty()) {
                    addView(
                        Ui.text(context, sub, 13f, pal.textFaint).apply { maxLines = 1 },
                        FrameLayout.LayoutParams(-1, 20, Gravity.TOP or Gravity.START).apply {
                            leftMargin = 58
                            topMargin = 34
                            rightMargin = 100
                        },
                    )
                }
                if (value.isNotEmpty()) {
                    addView(
                        chip("清空", sizePx = 16f, onClick = { clearDockSlot(index) }),
                        FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 40, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 10
                        },
                    )
                }
            }
            dockList.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 60).apply {
                    bottomMargin = 8
                },
            )
        }
    }

    private fun appLabelOf(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun renderCatalog() {
        rightList.removeAllViews()
        val inCard = slots.toSet()
        val inDock = dockSlots.mapNotNull { DockQuickApps.ctlId(it).takeIf { v -> v.isNotEmpty() } }.toSet()
        for (cat in SceneQuickControls.Category.values()) {
            val items = SceneQuickControls.ALL.filter { it.category == cat }
            if (items.isEmpty()) continue

            rightList.addView(
                Ui.text(context, "${cat.title}（${items.size}）", 17f, pal.textDim, bold = true),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = if (rightList.childCount == 0) 0 else 14
                    bottomMargin = 8
                },
            )

            // 每行 2 列均匀网格
            var i = 0
            while (i < items.size) {
                val pairRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                for (col in 0..1) {
                    val item = items.getOrNull(i + col)
                    if (item != null) {
                        val selected = if (targetDock) item.id in inDock else item.id in inCard
                        val other = if (targetDock) item.id in inCard else item.id in inDock
                        val card = buildCatalogTile(item, selected, other)
                        pairRow.addView(
                            card,
                            LinearLayout.LayoutParams(0, 72, 1f).apply {
                                if (col == 0) rightMargin = 12
                            },
                        )
                    } else {
                        pairRow.addView(
                            View(context),
                            LinearLayout.LayoutParams(0, 72, 1f),
                        )
                    }
                }
                rightList.addView(
                    pairRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = 8
                    },
                )
                i += 2
            }
        }
    }

    private fun buildCatalogTile(
        def: SceneQuickControls.ControlDef,
        selected: Boolean,
        inOtherTarget: Boolean,
    ): FrameLayout {
        val bgColor = if (selected) pal.accentSoft else pal.surfaceSoft
        val strokeColor = if (selected) pal.accent else Skin.NAV_STROKE
        return FrameLayout(context).apply {
            background = Ui.round(bgColor, 16f, if (selected) 2f else 1f, strokeColor)
            isClickable = true
            pressFeedback()
            setOnClickListener { toggleControl(def.id) }

            addView(
                Ui.text(context, def.label, 19f, pal.text, bold = true).apply { maxLines = 1 },
                FrameLayout.LayoutParams(-1, 26, Gravity.TOP or Gravity.START).apply {
                    leftMargin = 16
                    topMargin = 11
                    rightMargin = 104
                },
            )
            addView(
                Ui.text(context, def.description, 13f, pal.textFaint).apply { maxLines = 1 },
                FrameLayout.LayoutParams(-1, 20, Gravity.TOP or Gravity.START).apply {
                    leftMargin = 16
                    topMargin = 40
                    rightMargin = 104
                },
            )

            val badgeText = when {
                selected -> "已添加"
                inOtherTarget -> "已在另一处"
                else -> "+ 添加"
            }
            val badgeBg = when {
                selected -> pal.accent
                else -> pal.surfaceStrong
            }
            val badgeFg = when {
                selected -> pal.accentInk
                inOtherTarget -> pal.textFaint
                else -> pal.textDim
            }
            addView(
                Ui.text(context, badgeText, 14f, badgeFg, bold = selected).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(badgeBg, 14f)
                },
                FrameLayout.LayoutParams(if (inOtherTarget && !selected) 96 else 82, 32, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                    rightMargin = 12
                },
            )
        }
    }

    companion object {
        fun fromPrefs(context: Context, pal: Palette): SceneQuickControlsDialog =
            SceneQuickControlsDialog(
                context,
                pal,
                SceneQuickControls.PrefsStore(Prefs(context.applicationContext)),
                DockQuickApps.PrefsStore(Prefs(context.applicationContext)),
            )
    }
}
