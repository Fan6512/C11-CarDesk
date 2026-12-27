package com.cardesk.launcher.ui.map

/** Main-thread scope. A package name is not an owner: an A → B → A round trip has three owners. */
internal class MapSlotEpoch {
    class Ticket
    var current = Ticket()
        private set
    private var probe: Ticket? = null
    private var home: Ticket? = null
    fun renew() { current = Ticket(); probe = null; home = null }
    fun beginProbe(): Ticket? = if (probe != null) null else Ticket().also { probe = it }
    fun finishProbe(t: Ticket): Boolean {
        if (probe !== t) return false
        probe = null
        return true
    }
    fun armHome(): Ticket = Ticket().also { home = it }
    fun hasHome(): Boolean = home != null
    fun takeHome(t: Ticket): Boolean {
        if (home !== t) return false
        home = null
        return true
    }
}
