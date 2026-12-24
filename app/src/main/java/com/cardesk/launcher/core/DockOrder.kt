package com.cardesk.launcher.core

import kotlin.math.abs

/**
 * Dock 栏按钮与控件的自定义顺序模型（纯逻辑，可 JVM 单测）。
 *
 * Dock 共包含 **21 个**独立按钮/控件（返回 + 导航键 4 枚 + 媒体胶囊 + 空调电源 + 主驾温区 +
 * 风量 + 副驾温区 + A/C + AUTO + 内外循环 + 后除霜 + 前除霜 + 快捷应用 6 枚）。
 *
 * ## 2.0.21：快捷应用 2 → 6
 *
 * 用户把 Dock 上不用的按钮逐个删掉后反馈「还是只能 2 个 APP」——
 * 限制不在宽度，而在 [ALL] 里只登记了 `quick0` / `quick1`。
 * 这一版把 `quick2..quick5` 登记进来，[DEFAULT] **故意不动**（仍是 2 个），
 * 老用户升级后 Dock 不会被凭空塞满，要用的自己去编辑面板点「+ 快捷应用 N」。
 *
 * 布局仍走 [layout] 的**均分铺满**：控件宽度不变，项多了就靠间距收缩；
 * 21 项全开时总宽 2038 > 1864，会整体等比缩到 0.91，仍然零重叠零溢出。
 */
object DockOrder {

    const val KEY = "dock_item_order"

    const val ITEM_BACK = "back"
    const val ITEM_HOME = "home"
    const val ITEM_APPS = "apps"
    const val ITEM_SPLIT = "split"
    const val ITEM_360 = "360"
    const val ITEM_MEDIA = "media"
    const val ITEM_POWER = "power"
    const val ITEM_TEMP_DRIVER = "temp_driver"
    const val ITEM_FAN = "fan"
    const val ITEM_TEMP_PASS = "temp_pass"
    const val ITEM_AC = "ac"
    const val ITEM_AUTO = "auto"
    const val ITEM_CIRC = "circ"
    const val ITEM_DEFROST_R = "defrostR"
    const val ITEM_DEFROST_F = "defrostF"
    const val ITEM_QUICK0 = "quick0"
    const val ITEM_QUICK1 = "quick1"
    const val ITEM_QUICK2 = "quick2"
    const val ITEM_QUICK3 = "quick3"
    const val ITEM_QUICK4 = "quick4"
    const val ITEM_QUICK5 = "quick5"

    /** 快捷应用控件的前缀（`quick0`..`quick5`）。 */
    const val QUICK_PREFIX = "quick"

    /** 是否是快捷应用槽位控件。 */
    fun isQuickItem(id: String): Boolean =
        id.startsWith(QUICK_PREFIX) && id.removePrefix(QUICK_PREFIX).toIntOrNull() != null

    /** 快捷应用控件的槽位下标（非快捷控件返回 -1）。 */
    fun quickIndex(id: String): Int =
        if (isQuickItem(id)) id.removePrefix(QUICK_PREFIX).toIntOrNull() ?: -1 else -1

    /** 全部可用控件（21 项，含默认隐藏的 A/C、AUTO、前/后除霜与 6 个快捷槽）。 */
    val ALL: List<String> = listOf(
        ITEM_BACK,
        ITEM_HOME,
        ITEM_APPS,
        ITEM_SPLIT,
        ITEM_360,
        ITEM_MEDIA,
        ITEM_POWER,
        ITEM_TEMP_DRIVER,
        ITEM_FAN,
        ITEM_TEMP_PASS,
        ITEM_AC,
        ITEM_AUTO,
        ITEM_CIRC,
        ITEM_DEFROST_R,
        ITEM_DEFROST_F,
        ITEM_QUICK0,
        ITEM_QUICK1,
        ITEM_QUICK2,
        ITEM_QUICK3,
        ITEM_QUICK4,
        ITEM_QUICK5,
    )

    /** 默认显示顺序（快捷槽只给 2 个，其余 4 个由用户按需添加）。 */
    val DEFAULT: List<String> = listOf(
        ITEM_BACK,
        ITEM_HOME,
        ITEM_APPS,
        ITEM_SPLIT,
        ITEM_360,
        ITEM_MEDIA,
        ITEM_POWER,
        ITEM_TEMP_DRIVER,
        ITEM_FAN,
        ITEM_TEMP_PASS,
        ITEM_CIRC,
        ITEM_QUICK0,
        ITEM_QUICK1,
    )

    private val VALID_SET: Set<String> = ALL.toSet()

    /** v2 前缀：显式保存用户自定义子集（允许删减按键/控件，不再强制补齐缺失项）。 */
    const val CUSTOM_PREFIX = "v2:"

    /**
     * 17 项时代「13 项默认 + 3 项手动添加、唯独缺 back」的老数据条数。
     *
     * 只用于 [parse] 的升级兼容，**不要**再写成 `ALL.size - 1`：
     * 2.0.21 把快捷槽扩到 6 后 ALL 是 21 项，减法会算成 20，老数据就补不回返回键了。
     */
    private const val LEGACY_V16_COUNT = 16

    /** 设计坐标系基准宽与左右留白。 */
    const val DESIGN_W = 1920f
    const val BASE_PAD_X = 28f

    /** 每个控件的布局槽位结果。 */
    data class Slot(
        val id: String,
        val left: Float,
        val width: Float,
    ) {
        val right: Float get() = left + width
        val centerX: Float get() = left + width / 2f
    }

    /** 单个控件在 1920 设计坐标系下的标准宽度。 */
    fun widthOf(id: String): Float = when (id) {
        ITEM_MEDIA -> 354f
        ITEM_TEMP_DRIVER -> 205f
        ITEM_TEMP_PASS -> 207f
        ITEM_AC -> 56f
        ITEM_AUTO -> 64f
        else -> 72f
    }

    /** 控件/按键的中文名称（编辑态「可添加」面板与日志展示用）。 */
    fun labelOf(id: String): String = when (id) {
        ITEM_BACK -> "返回"
        ITEM_HOME -> "首页"
        ITEM_APPS -> "应用"
        ITEM_SPLIT -> "分屏"
        ITEM_360 -> "360环影"
        ITEM_MEDIA -> "媒体卡片"
        ITEM_POWER -> "空调电源"
        ITEM_TEMP_DRIVER -> "主驾温度"
        ITEM_FAN -> "风量"
        ITEM_TEMP_PASS -> "副驾温度"
        ITEM_AC -> "A/C"
        ITEM_AUTO -> "AUTO"
        ITEM_CIRC -> "内外循环"
        ITEM_DEFROST_R -> "后除霜"
        ITEM_DEFROST_F -> "前除霜"
        ITEM_QUICK0 -> "快捷应用1"
        ITEM_QUICK1 -> "快捷应用2"
        ITEM_QUICK2 -> "快捷应用3"
        ITEM_QUICK3 -> "快捷应用4"
        ITEM_QUICK4 -> "快捷应用5"
        ITEM_QUICK5 -> "快捷应用6"
        else -> id
    }

    /**
     * 清理用户自定义子集：去空、去重、过滤未知 ID，**保留删减结果**（不补齐缺失项）。
     * 若全部被清空则兜底保留 [ITEM_HOME]，确保 Dock 栏不会空置不可用。
     */
    fun sanitize(raw: List<String>): List<String> {
        val seen = LinkedHashSet<String>(raw.size)
        for (item in raw) {
            val trimmed = item.trim()
            if (trimmed in VALID_SET) seen.add(trimmed)
        }
        if (seen.isEmpty()) return listOf(ITEM_HOME)
        return seen.toList()
    }

    /** 规整全量顺序：去空、去重、过滤未知 ID，缺失项按全量顺序补齐（恰好 [ALL].size 项）。 */
    fun normalize(raw: List<String>): List<String> {
        val seen = LinkedHashSet<String>(ALL.size)
        for (item in raw) {
            val trimmed = item.trim()
            if (trimmed in VALID_SET) seen.add(trimmed)
        }
        for (def in ALL) {
            seen.add(def)
        }
        return seen.toList()
    }

    fun parse(csv: String): List<String> {
        if (csv.isBlank()) return DEFAULT
        if (csv.startsWith(CUSTOM_PREFIX)) {
            val body = csv.removePrefix(CUSTOM_PREFIX)
            val parts = body.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return if (parts.isEmpty()) listOf(ITEM_HOME) else sanitize(parts)
        }
        val parts = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        // 升级兼容：老版本（17 项时代）已保存的 16 项自定义顺序不含 back 时，把返回键补到最左侧。
        // 2.0.21 起 ALL 变成 21 项，这里**不能**再写 ALL.size - 1，否则老数据一律不认。
        if (ITEM_BACK !in parts && parts.size == LEGACY_V16_COUNT && parts.all { it in VALID_SET }) {
            return normalize(listOf(ITEM_BACK) + parts)
        }
        val cleaned = sanitize(parts)
        return if (cleaned.isEmpty()) DEFAULT else cleaned
    }

    fun toCsv(order: List<String>): String = CUSTOM_PREFIX + sanitize(order).joinToString(",")

    /** 将 [fromIndex] 位置的控件移动到 [toIndex]，保留当前子集并返回新列表。 */
    fun move(order: List<String>, fromIndex: Int, toIndex: Int): List<String> {
        val list = sanitize(order).toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
            return list
        }
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        return list
    }

    /** 删除指定控件/按键（至少保留 1 项，防止整个 Dock 栏变空）。 */
    fun remove(order: List<String>, id: String): List<String> {
        val list = sanitize(order)
        if (list.size <= 1 || id !in list) return list
        return list.filter { it != id }
    }

    /** 向当前 Dock 末尾添加一个已移除的控件/按键（已存在或非法 ID 忽略）。 */
    fun add(order: List<String>, id: String): List<String> {
        val trimmed = id.trim()
        val list = sanitize(order)
        if (trimmed !in VALID_SET || trimmed in list) return list
        return list + trimmed
    }

    /** 当前未在 Dock 上显示、可重新添加的控件/按键列表（按全量顺序排列）。 */
    fun missing(order: List<String>): List<String> {
        val present = sanitize(order).toSet()
        return ALL.filter { it !in present }
    }

    /**
     * 计算整条 Dock 在给定宽度 [totalWidth] 下所有剩余控件的精确水平坐标。
     *
     * 控件本身尺寸保持不变（与 `DockBarView` 设计一致）：
     * - 剩余 ≥2 项时，首项贴左留白、末项贴右留白，中间所有间距**严格均分铺满整条 Dock**；
     * - 仅剩 1 项时水平居中；
     * - 若极端窄屏连控件总宽都放不下，则整体等比缩放避免溢出。
     */
    fun layout(order: List<String>, totalWidth: Float): List<Slot> {
        val items = sanitize(order)
        if (items.isEmpty() || totalWidth <= 0f) return emptyList()
        val totalItemW = items.sumOf { widthOf(it).toDouble() }.toFloat()
        val pad = BASE_PAD_X * (totalWidth / DESIGN_W)
        val avail = (totalWidth - pad * 2f).coerceAtLeast(1f)
        val scale = if (totalItemW > avail) avail / totalItemW else 1f
        val scaledItemW = totalItemW * scale
        if (items.size == 1) {
            val w = widthOf(items[0]) * scale
            return listOf(Slot(items[0], (totalWidth - w) / 2f, w))
        }
        val gap = ((avail - scaledItemW) / (items.size - 1)).coerceAtLeast(0f)
        var x = pad
        return items.map { id ->
            val w = widthOf(id) * scale
            val slot = Slot(id, x, w)
            x += w + gap
            slot
        }
    }

    /**
     * 拖动过程中根据被拖控件当前中心 [dragCenterX] 计算无振荡的目标下标。
     *
     * 对所有候选下标 `k`，把 [dragId] 放到位置 `k` 后计算其中心 `cx(k)`：
     * 由于 `cx(0) < cx(1) < ... < cx(n-1)` 严格单调递增，取与 [dragCenterX] 距离最小的 `k`
     * 在数学上唯一且绝不来回抖动（即使 354px 媒体胶囊越过 72px 按键也完全平稳）。
     */
    fun targetIndexForCenter(
        order: List<String>,
        dragId: String,
        dragCenterX: Float,
        totalWidth: Float,
    ): Int {
        val norm = sanitize(order)
        val from = norm.indexOf(dragId)
        if (from < 0) return -1
        var bestIdx = from
        var bestDist = Float.MAX_VALUE
        for (candidate in norm.indices) {
            val trial = move(norm, from, candidate)
            val slot = layout(trial, totalWidth)[candidate]
            val dist = abs(slot.centerX - dragCenterX)
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = candidate
            }
        }
        return bestIdx
    }
}
