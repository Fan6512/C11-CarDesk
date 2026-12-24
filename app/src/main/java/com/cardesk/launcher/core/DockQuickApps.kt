package com.cardesk.launcher.core

/**
 * Dock **快捷应用**槽位（第五十四轮新增）。
 *
 * Dock 第五十四轮起是四段：**导航键 · 音乐卡 · 空调簇 · 快捷应用**。
 * 三段之间不再刻意留大空隙，省下来的空间放快捷应用（默认 [SLOTS] 个槽位），
 * 槽位内容由用户自己配置。
 *
 * ## 为什么要做成纯逻辑
 *
 * 配置是「槽位 → 包名」的映射，用户随时可能：
 * - 把同一个应用填到两个槽位（要去重）；
 * - 填超过 [SLOTS] 个（要截断）；
 * - 清空某个槽位（空串要剔掉）；
 * - 填一个没装 / 已被卸载的应用（真机上要兜底成「空槽」）。
 *
 * 所以「怎么存」和「怎么画」必须分开：
 * 这里只管**存取与规整**（可单测），画的部分在 `ui/shell/DockBarView.kt`。
 *
 * 存储格式：**逗号分隔的包名**，按槽位顺序 —— 与 `Prefs.appOrder` 同一套路，
 * 不引入任何新的序列化设施（项目禁止 org.json）。
 */
object DockQuickApps {

    /**
     * 槽位数。
     *
     * 第五十四轮用户定的是 3 个；第九十六轮减到 2 个（图标放大）；
     * **2.0.21** 用户把 Dock 上不用的按钮删掉后要求「允许添加更多的 APP」——
     * 扩到 6 个。
     *
     * ## 6 个为什么放得下
     *
     * Dock 走 `DockOrder.layout()` **均分铺满**（不是固定坐标）：
     * 每个控件宽度不变、间距按剩余宽度均分。用户删掉一个控件就腾出一份间距 + 一份控件宽，
     * 所以「快捷应用变多」不会溢出，只会在极端情况（21 项全开）整体等比缩到 0.91。
     * 真正的上限不是像素，而是 [com.cardesk.launcher.core.DockOrder.ALL] 里登记了几个
     * `quickN` —— 两边必须同步（`DockQuickAppsTest` 会锁住这个关系）。
     */
    const val SLOTS = 6

    /** 持久化键（逗号分隔的包名，按槽位顺序）。 */
    const val KEY = "dock_quick_apps"

    /**
     * 车控键前缀（2.0.20）。
     *
     * Dock 的 [SLOTS] 个快捷槽位既能放应用、也能放一键车控：
     * 车控项存成 `ctl:<车控ID>`（ID 就是 [SceneQuickControls.ALL] 里的 id），
     * 应用仍存包名。两者共用一个字符串列表，去重 / 截断 / 空槽语义完全不用改，
     * 只有「怎么画、点了做什么」按前缀分岔。
     */
    const val CTL_PREFIX = "ctl:"

    /** 是否车控项。 */
    fun isCtl(value: String): Boolean = value.startsWith(CTL_PREFIX)

    /** 车控项 → 存进槽位的字符串。 */
    fun ctlValue(id: String): String = CTL_PREFIX + id

    /** 车控项 → 车控 ID（非车控项返回空串）。 */
    fun ctlId(value: String): String = if (isCtl(value)) value.removePrefix(CTL_PREFIX) else ""

    /** 车控项 → 车控定义（未命中返回 null，画成空槽）。 */
    fun ctlDef(value: String): SceneQuickControls.ControlDef? =
        SceneQuickControls.defOf(ctlId(value))

    /** 逗号分隔字符串 → 槽位列表（空串 = 未配置）。 */
    fun parse(csv: String): List<String> = normalize(csv.split(','))

    /** 槽位列表 → 逗号分隔字符串。 */
    fun toCsv(pkgs: List<String>): String = normalize(pkgs).joinToString(",")

    /**
     * 规整：去空白 → 去空 → 去重 → 截断到 [SLOTS]。
     *
     * 去重时保留**第一次出现**的位置（也就是靠前的槽位优先）。
     */
    fun normalize(pkgs: List<String>): List<String> =
        pkgs.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(SLOTS)

    /**
     * 补齐成 [SLOTS] 个槽位（不足的用空串占位）。
     *
     * 画的时候按槽位下标取，空串 = 该槽位空着（画「+」占位）。
     */
    fun pad(pkgs: List<String>): List<String> {
        val n = normalize(pkgs)
        return List(SLOTS) { n.getOrElse(it) { "" } }
    }

    /**
     * 把槽位列表里的某一格换成新值（换完仍然去重 + 截断）。
     *
     * @param current 当前槽位列表（可以不足 [SLOTS]）
     * @param index 槽位下标
     * @param pkg 新包名（空串 = 清空该槽位）
     */
    fun withSlot(current: List<String>, index: Int, pkg: String): List<String> {
        if (index !in 0 until SLOTS) return normalize(current)
        val padded = pad(current).toMutableList()
        padded[index] = pkg.trim()
        return normalize(padded)
    }

    /** 读写通道（便于单测替身）。 */
    interface Store {
        fun load(): List<String>
        fun save(pkgs: List<String>)
    }

    /** 基于 [Prefs] 的实现。 */
    class PrefsStore(private val prefs: Prefs) : Store {
        override fun load(): List<String> = parse(prefs.stringValue(KEY, ""))
        override fun save(pkgs: List<String>) = prefs.setStringValue(KEY, toCsv(pkgs))
    }
}
