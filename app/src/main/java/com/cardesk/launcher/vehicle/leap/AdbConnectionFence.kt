package com.cardesk.launcher.vehicle.leap

enum class AdbConnectionPhase { IDLE, CONNECTING, READY, FAILED }

data class AdbConnectionSnapshot(
    val state: AdbConnectionPhase,
    val detail: String,
    val shellUid: String = "",
    val failure: String = "",
)

/** Captured once under the publication fence; never substitutes a newer connection. */
internal data class AdbConnectionLease<T : Any>(
    val generation: Long,
    val connection: T,
    val status: AdbConnectionSnapshot,
)

/** Single publication fence for live and pending connections. No socket or Android dependency. */
internal class AdbConnectionFence<T : Any>(
    private val alive: (T) -> Boolean,
    private val close: (T) -> Unit,
) {
    private var generation = 0L
    private var pending: T? = null
    private var current: T? = null
    private var status = AdbConnectionSnapshot(AdbConnectionPhase.IDLE, "未连接")

    @Synchronized fun snapshot(): AdbConnectionSnapshot {
        if (status.state == AdbConnectionPhase.READY && current?.let(alive) != true) {
            current?.let(close)
            current = null
            status = AdbConnectionSnapshot(AdbConnectionPhase.FAILED, "ADB 已断开，请手动重连", failure = "连接已失效")
        }
        return status
    }

    @Synchronized fun live(): T? = current.takeIf { snapshot().state == AdbConnectionPhase.READY }

    @Synchronized fun lease(ticket: Long? = null): AdbConnectionLease<T>? {
        val observed = snapshot()
        if (observed.state != AdbConnectionPhase.READY || (ticket != null && generation != ticket)) return null
        return current?.let { AdbConnectionLease(generation, it, observed) }
    }

    @Synchronized fun consume(lease: AdbConnectionLease<T>): T? =
        lease.connection.takeIf { isReady(lease.generation) && current === it }

    @Synchronized fun begin(detail: String): Long? {
        if (snapshot().state in setOf(AdbConnectionPhase.READY, AdbConnectionPhase.CONNECTING)) return null
        ++generation
        status = AdbConnectionSnapshot(AdbConnectionPhase.CONNECTING, detail)
        return generation
    }

    @Synchronized fun active(ticket: Long): Boolean =
        generation == ticket && status.state == AdbConnectionPhase.CONNECTING

    @Synchronized fun isReady(ticket: Long): Boolean =
        generation == ticket && snapshot().state == AdbConnectionPhase.READY

    @Synchronized fun track(ticket: Long, candidate: T): Boolean {
        if (!active(ticket) || pending != null) return false
        pending = candidate
        return true
    }

    @Synchronized fun rejectAttempt(ticket: Long) {
        if (!active(ticket)) return
        pending?.let(close)
        pending = null
    }

    @Synchronized fun ready(ticket: Long, candidate: T, uid: String): Boolean {
        if (!active(ticket) || pending !== candidate || !alive(candidate) ||
            uid.isEmpty() || uid.any { it !in '0'..'9' }) return false
        pending = null
        current = candidate
        status = AdbConnectionSnapshot(AdbConnectionPhase.READY, "ADB 已连接（uid=$uid）", uid)
        return true
    }

    @Synchronized fun failed(ticket: Long, reason: String) {
        if (!active(ticket)) return
        rejectAttempt(ticket)
        status = AdbConnectionSnapshot(AdbConnectionPhase.FAILED, "ADB 未连接：$reason", failure = reason)
    }

    @Synchronized fun stop() {
        ++generation
        pending?.let(close)
        current?.let(close)
        pending = null
        current = null
        status = AdbConnectionSnapshot(AdbConnectionPhase.IDLE, "已断开")
    }
}
