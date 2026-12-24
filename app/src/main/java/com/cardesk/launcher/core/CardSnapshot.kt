package com.cardesk.launcher.core

/**
 * 车况卡的**状态文案**拼装（2026-12-14 从 `core/car3d/CardSnapshot` 迁出）。
 *
 * 原来它和写实车模放在同一个包里，但里面这两样其实与 3D 毫无关系：
 * 把「哪几扇门 / 哪几扇窗 / 后备箱开着」拼成一句话、并给每一段标上该用哪种告警色。
 * 车模（`core/car3d`）整块移除后，这段文案逻辑被车况卡继续用着，所以单独留在 core。
 *
 * 规则（与设计规范 §2.4 一致）：
 * - 0 处未关 → 一句「全车已关」（[StatusKind.NONE]，弱化色）；
 * - 1~2 处 → 逐项列出（门 / 后备箱用 [StatusKind.DOOR]，车窗用 [StatusKind.WINDOW]），
 *   调用方在末尾补「 未关」；
 * - ≥3 处 → 合并成一句（[StatusKind.GENERIC]，句子自带「未关」）：
 *   有门有窗「车门、窗未关」/ 只有门「车门未关」/ 只有窗「车窗未关」。
 */
object CardSnapshot {

    /** 一段文案的告警类别 —— 决定画什么颜色。 */
    enum class StatusKind {
        /** 全车已关（弱化色）。 */
        NONE,

        /** 车门 / 后备箱（车身告警色）。 */
        DOOR,

        /** 车窗（车窗告警色）。 */
        WINDOW,

        /** 合并句（自带「未关」，不再补后缀）。 */
        GENERIC,
    }

    /** 一段可着色的文案。 */
    data class StatusPart(val text: String, val kind: StatusKind)

    /**
     * 把开门 / 开窗 / 后备箱状态拼成文案片段。
     *
     * @param openDoorLabels 开着的门（含后备箱）的标签，例如「左前门」
     * @param openWindowLabels 开着的窗的标签，例如「左前窗」
     * @param trunkOpen 后备箱是否开着
     */
    fun statusParts(
        openDoorLabels: List<String>,
        openWindowLabels: List<String>,
        trunkOpen: Boolean,
    ): List<StatusPart> {
        if (openDoorLabels.isEmpty() && openWindowLabels.isEmpty() && !trunkOpen) {
            return listOf(StatusPart("全车已关", StatusKind.NONE))
        }
        val out = ArrayList<StatusPart>(openDoorLabels.size + openWindowLabels.size + 1)
        for (label in openDoorLabels) out.add(StatusPart(label, StatusKind.DOOR))
        for (label in openWindowLabels) out.add(StatusPart(label, StatusKind.WINDOW))
        if (trunkOpen) out.add(StatusPart("后备箱", StatusKind.DOOR))
        // 1~2 处逐项列出（调用方补「 未关」）；3 处以上太长，合并成一句。
        if (out.size <= 2) return out
        val hasDoor = openDoorLabels.isNotEmpty() || trunkOpen
        val hasWindow = openWindowLabels.isNotEmpty()
        val merged = when {
            hasDoor && hasWindow -> "车门、窗未关"
            hasDoor -> "车门未关"
            else -> "车窗未关"
        }
        return listOf(StatusPart(merged, StatusKind.GENERIC))
    }
}
