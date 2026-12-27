package com.cardesk.launcher.ui.map

/** Inputs already refer to one explicit display. Unknown is never affirmative visibility. */
internal object MapWindowPolicy {
    data class Layer(val owner: String?, val app: Boolean, val focused: Boolean, val z: Int,
        val intersectsCard: Boolean = false, val exactCard: Boolean = false, val ownMask: Boolean = false, val coversArea: Boolean = false)

    fun centerClear(layers: List<Layer>?, desktop: String, map: String): Boolean {
        val base = layers?.firstOrNull { it.owner == desktop && it.app && it.focused } ?: return false
        return layers.none { w -> w.owner?.contains("carcontrol", ignoreCase = true) == true ||
            (w.z > base.z && w.intersectsCard && w.owner != desktop && !(w.owner == map && w.exactCard)) }
    }

    fun instrumentOwner(layers: List<Layer>?, desktop: String, attachedHere: Boolean): String? {
        val visible = layers?.filterNot { attachedHere && it.owner == desktop && it.ownMask } ?: return null
        val owner = visible.firstOrNull()?.owner ?: return null
        return owner.takeIf { it != desktop && visible.any { w -> w.coversArea } && visible.all { window -> window.owner == owner && window.app } }
    }
}
