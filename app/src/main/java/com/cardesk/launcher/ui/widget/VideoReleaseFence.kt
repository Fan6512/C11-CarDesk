package com.cardesk.launcher.ui.widget

import java.util.concurrent.atomic.AtomicReference

/**
 * Main-thread wallpaper resource owner. An invalidation fences all delayed UI work.
 * A release in progress still owns the codec; only the latest ready callback may run
 * after release completion (including when the current player reference is null).
 */
internal class VideoReleaseFence {
    var generation: Long = 0
        private set
    var releasing: Boolean = false
        private set
    private var ready: (() -> Unit)? = null

    fun invalidate(): Long {
        ready = null
        return ++generation
    }

    fun current(ticket: Long): Boolean = ticket == generation
    fun canStart(ticket: Long): Boolean = current(ticket) && !releasing
    fun permitsUi(ticket: Long, visible: Boolean, attached: Boolean): Boolean =
        visible && attached && canStart(ticket)

    fun beginRelease() {
        check(!releasing)
        releasing = true
    }

    fun whenFree(action: (() -> Unit)?) {
        ready = action
        drain()
    }

    fun finishRelease() {
        check(releasing)
        releasing = false
        drain()
    }

    private fun drain() {
        if (releasing) return
        val next = ready
        ready = null
        next?.invoke()
    }
}

/** Surface callbacks belong to one host attachment, regardless of playback request generations. */
internal class VideoHostSurfaceEpoch {
    private var epoch = 0L
    var attached = false
        private set

    fun attach(): Long {
        attached = true
        return ++epoch
    }

    fun detach() {
        attached = false
        ++epoch
    }

    fun current(ticket: Long): Boolean = attached && ticket == epoch
}

/** Decode/PixelCopy work remains owned until its actual completion, not UI cancellation. */
internal class VideoSampleFlight {
    private val owner = AtomicReference<Any?>(null)

    fun acquire(): Any? {
        val ticket = Any()
        return ticket.takeIf { owner.compareAndSet(null, ticket) }
    }

    fun finish(ticket: Any) {
        owner.compareAndSet(ticket, null)
    }
}

internal object VideoSamplingGate {
    val flight = VideoSampleFlight()
}

/** Playback codec ownership also spans two LauncherView instances during recreation. */
internal class VideoPlayerFlight {
    private val failed = Any()
    private val owner = AtomicReference<Any?>(null)

    fun acquire(): Any? {
        val ticket = Any()
        return ticket.takeIf { owner.compareAndSet(null, ticket) }
    }

    fun finish(ticket: Any, confirmed: Boolean) {
        owner.compareAndSet(ticket, if (confirmed) null else failed)
    }

    val blocked: Boolean get() = owner.get() === failed
}

internal object VideoPlaybackGate {
    val flight = VideoPlayerFlight()
}

internal fun videoSampleSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, 256.0 / width, 144.0 / height)
    return (width * scale).toInt().coerceAtLeast(1) to
        (height * scale).toInt().coerceAtLeast(1)
}
