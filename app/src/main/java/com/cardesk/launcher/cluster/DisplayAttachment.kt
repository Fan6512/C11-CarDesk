package com.cardesk.launcher.cluster

internal class DisplayAttachment<T : Any> {
    private var id = -1
    private var selected: T? = null
    fun select(id: Int, screen: T?) { this.id = id; selected = if (id > 0) screen else null }
    fun removed(id: Int) { if (this.id == id) { this.id = -1; selected = null } }
    fun matches(id: Int, screen: T) = id > 0 && this.id == id && selected === screen
}
