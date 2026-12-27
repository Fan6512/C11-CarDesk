package com.cardesk.launcher.ui.map

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.vehicle.leap.OemPanelGuard
import java.util.concurrent.Executors

/** UI reads snapshots, never shell or a blocking window query. At most one outstanding scan per observer. */
internal class WindowSampler(private val panelContext: Context? = null, private val changed: (() -> Unit)? = null) {
    private var epoch = Any()
    private var busy = false
    private var requested = -1
    private var startedAt = -500L
    private var value: ScopedObservation<List<MapWindowEvidence.Window>>? = null
    fun reset() { epoch = Any(); requested = -1; value = null; startedAt = -500L }
    fun read(id: Int): List<MapWindowEvidence.Window>? {
        if (id < 0) return null
        if (requested != id) { reset(); requested = id }
        val now = SystemClock.elapsedRealtime()
        if (!busy && now - startedAt >= 350) {
            val scope = epoch
            busy = true; startedAt = now
            once(id, panelContext) { sample, key ->
                busy = false
                if (epoch === scope && requested == id) {
                    key?.let(OemPanelGuard::acceptKey)
                    value = ScopedObservation(id, now, sample); changed?.invoke()
                }
            }
        }
        return value?.on(id, now)
    }
    companion object {
        private val main = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "cardesk-map-windows").apply { isDaemon = true } }
        fun once(id: Int, context: Context?, done: (List<MapWindowEvidence.Window>?, OemPanelGuard.Reading?) -> Unit) {
            val start = SystemClock.elapsedRealtime()
            worker.execute {
                val key = context?.let { OemPanelGuard.readKey(it) }
                val ws = runCatching { MapWindowEvidence.onDisplay(id) }.getOrNull()
                main.post {
                    if (SystemClock.elapsedRealtime() - start <= 1000) done(ws, key)
                    else done(null, null)
                }
            }
        }
    }
}
