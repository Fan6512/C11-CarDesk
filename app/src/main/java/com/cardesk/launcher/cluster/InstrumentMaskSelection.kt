package com.cardesk.launcher.cluster

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display

/** A numerical ID outlives neither removal nor this process. Reconnect/restart requires a new user choice. */
internal object InstrumentMaskSelection {
    private val lease = DisplayAttachment<Display>()
    private var manager: DisplayManager? = null
    private var chosenName: String? = null
    private fun dm(c: Context): DisplayManager {
        manager?.let { return it }
        return c.applicationContext.getSystemService(DisplayManager::class.java).also {
            it.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayRemoved(id: Int) = lease.removed(id)
                override fun onDisplayChanged(id: Int) = Unit
                override fun onDisplayAdded(id: Int) = Unit
            }, Handler(Looper.getMainLooper()))
            manager = it
        }
    }
    fun options(c: Context): List<Display> = dm(c).displays.filter { it.displayId > 0 && it.isValid &&
        it.name.isNotBlank() && it.flags and Display.FLAG_PRIVATE == 0 }.let { screens ->
        screens.filter { d -> screens.count { it.name == d.name } == 1 }
    }
    fun pick(c: Context, chosen: Display?) {
        val d = options(c).singleOrNull { it === chosen }
        chosenName = d?.name
        lease.select(d?.displayId ?: -1, d)
    }
    fun current(c: Context, expected: Int): Display? =
        options(c).singleOrNull { it.displayId == expected && it.name == chosenName && lease.matches(expected, it) }
}
