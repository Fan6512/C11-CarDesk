package com.cardesk.launcher.blind

import java.util.concurrent.atomic.AtomicReference

/** Process-local synthetic decoder gate. Unknown cleanup never silently becomes idle or busy. */
internal class BlindDemoDecoderGate {
    private enum class State { IDLE, RUNNING, CLEANUP_UNCONFIRMED }
    enum class Start { Started, Busy, CleanupUnconfirmed }
    private val state = AtomicReference(State.IDLE)

    fun tryStart(): Start {
        while (true) when (state.get()) {
            State.IDLE -> if (state.compareAndSet(State.IDLE,State.RUNNING)) return Start.Started
            State.RUNNING -> return Start.Busy
            State.CLEANUP_UNCONFIRMED -> return Start.CleanupUnconfirmed
        }
    }

    /** Called once, in the owning worker's finally. A cancelled dialog cannot reset this gate. */
    fun finish(cleanupConfirmed: Boolean) {
        check(state.compareAndSet(State.RUNNING,if (cleanupConfirmed) State.IDLE else State.CLEANUP_UNCONFIRMED))
    }
}
