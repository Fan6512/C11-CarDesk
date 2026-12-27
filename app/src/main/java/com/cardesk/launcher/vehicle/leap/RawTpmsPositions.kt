package com.cardesk.launcher.vehicle.leap

/** Read-only 839 wheel-position carousel. Raw positions are not physical wheel identities. */
data class RawTpmsPositions(
    val position: Int? = null,
    val positionAt: Long = 0L,
    val latestAt: Long = 0L,
    val pressures: Map<Int, Sample> = emptyMap(),
    val temperatures: Map<Int, Sample> = emptyMap(),
) {
    data class Sample(val value: Float, val at: Long)
    companion object {
        const val PAIR_MS = 50L
        const val DISPLAY_TTL_MS = 60_000L
    }

    /** Original ordered events only. Reject same-time/out-of-order frames conservatively. */
    fun accept(event: Int, raw: Double?, at: Long): RawTpmsPositions {
        if (event !in setOf(22100, 22107, 22109) || at <= latestAt || at <= 0) return this
        if (event == 22100) {
            val pos = raw?.takeIf { it in 0.0..3.0 && it % 1.0 == 0.0 }?.toInt()
            return copy(position = pos, positionAt = at, latestAt = at)
        }
        val pos = position?.takeIf { at - positionAt in 1L..PAIR_MS }
            ?: return copy(position = null, latestAt = at)
        val value = raw?.takeIf {
            if (event == 22107) it in 1.0..500.0 else it in -40.0..120.0
        }?.toFloat()
        val source = if (event == 22107) pressures else temperatures
        val next = source.toMutableMap()
        if (value == null) next.remove(pos) else next[pos] = Sample(value, at)
        return if (event == 22107) copy(latestAt = at, pressures = next.toMap())
            else copy(latestAt = at, temperatures = next.toMap())
    }
    fun describe(now: Long): String = (0..3).joinToString(" · ") { pos ->
        fun field(map: Map<Int, Sample>, unit: String) =
            map[pos]?.takeIf { it.at in 1L..now && now - it.at <= DISPLAY_TTL_MS }
                ?.let { it.value.toString() + unit + "(" + (now-it.at) + "ms)" } ?: "--"
        "pos" + pos + " " + field(pressures,"kPa") + " / " + field(temperatures,"°C")
    }
}
