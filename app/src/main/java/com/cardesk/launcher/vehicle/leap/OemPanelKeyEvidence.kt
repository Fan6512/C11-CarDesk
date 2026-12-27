package com.cardesk.launcher.vehicle.leap

/** An unavailable settings provider is never a synthetic zero/closing edge. */
internal class OemPanelKeyEvidence {
    var value: Int? = null
        private set
    private var at = -1L
    private var onSince = -1L
    var unknown = true
        private set

    fun observe(read: Int?, time: Long): Boolean {
        if (time <= at) return false
        at = time; unknown = read == null
        if (read == null) return false
        val rise = read != 0 && read != value // original firmware also signals a different panel with another nonzero code.
        if (rise) onSince = time
        value = read
        return rise
    }
    fun holds(now: Long): Boolean = value?.let { it != 0 && (unknown || now - at > 1_600 || now - onSince < 8_000) } == true
}
