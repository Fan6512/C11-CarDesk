package com.cardesk.launcher.ui.pip

/** Only a successful DOWN starts a stream. A failed move never becomes a delayed replay. */
internal class ForwardGesture {
    private var open = false
    var paused = false
        private set
    fun pause() { reset(); paused = true }
    fun resume() { reset(); paused = false }
    fun reset() { open = false }
    fun forward(down: Boolean, terminal: Boolean, send: () -> Boolean): Boolean {
        if (paused || (!down && !open)) return false
        val accepted = send()
        open = accepted && !terminal
        return accepted
    }
}
