package com.cardesk.launcher.ui.map

internal data class ScopedObservation<T>(val displayId: Int, val started: Long, val value: T?) {
    fun on(id: Int, now: Long): T? = if (id >= 0 && id == displayId && now - started in 0..1000) value else null
}
