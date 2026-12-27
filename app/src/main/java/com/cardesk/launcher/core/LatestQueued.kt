package com.cardesk.launcher.core

/** At most one waiting item; a running owner's claim transfers it out of the queue. */
internal class LatestQueued<T : Any, K : Any>(private val key: (T) -> K) {
    private var queued: T? = null

    @Synchronized fun replace(next: T): T? {
        val previous = queued
        queued = next
        return previous
    }

    @Synchronized fun claim(owner: K): Boolean {
        val waiting = queued ?: return false
        if (key(waiting) !== owner) return false
        queued = null
        return true
    }

    @Synchronized fun clear(): T? {
        val previous = queued
        queued = null
        return previous
    }
}
