package com.cardesk.launcher.vehicle.leap

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Transport disposition, not evidence that a vehicle applied any requested change. */
enum class WriteOutcome {
    NOT_DISPATCHED, ACCEPTED, UNCONFIRMED, DENIED;

    val canFallback: Boolean get() = this == NOT_DISPATCHED
    val accepted: Boolean get() = this == ACCEPTED
}

/** A transport acknowledgement is not the required state readback. */
internal inline fun WriteOutcome.requireReadback(readback: () -> Boolean): WriteOutcome =
    if (!accepted) this else if (runCatching(readback).getOrDefault(false)) this else WriteOutcome.UNCONFIRMED

/** Evaluate another route only when this route was definitely never dispatched. */
internal inline fun WriteOutcome.ifNotDispatched(fallback: () -> WriteOutcome): WriteOutcome =
    if (canFallback) fallback() else this

/** An already selected authorized ADB lease returning null did not confirm completion. */
internal fun completedShellOutcome(completeReceipt: String?): WriteOutcome =
    if (completeReceipt.isNullOrEmpty()) WriteOutcome.UNCONFIRMED else WriteOutcome.ACCEPTED

internal object PrivilegeProtocol {
    const val INFO_LIMIT = 64 * 1024
    const val RESPONSE_LIMIT = 1024 * 1024

    enum class Failure(val label: String) {
        OFFLINE("服务未连接"), TIMEOUT("连接或读取超时"), DENIED("服务拒绝授权"),
        INVALID("协议响应无法确认"), OVERSIZE("响应超出限制"), HTTP("HTTP 请求失败"),
        REJECTED("服务报告失败"), IO("连接结果未确认")
    }

    // A response proves matching protocol and reachability, not trusted peer identity or permission.
    fun infoMatches(success: Any?, app: Any?, pid: Any?, port: Any?, expectedPort: Int): Boolean =
        success == true && app == "C11Privilege" && positiveInt(pid) && port is Number &&
            port.toDouble() == expectedPort.toDouble()

    private fun positiveInt(value: Any?): Boolean {
        val n = (value as? Number)?.toDouble() ?: return false
        return n.isFinite() && n in 1.0..Int.MAX_VALUE.toDouble() && n % 1.0 == 0.0
    }

    fun responseFailure(code: Int): Failure? = when {
        code == 401 || code == 403 -> Failure.DENIED
        code !in 200..299 -> Failure.HTTP
        else -> null
    }

    fun preflightFailure(failure: Failure?): WriteOutcome = when (failure) {
        Failure.OFFLINE -> WriteOutcome.NOT_DISPATCHED
        Failure.DENIED -> WriteOutcome.DENIED
        else -> WriteOutcome.UNCONFIRMED
    }

    fun dispatched(failure: Failure?, acknowledged: Boolean): WriteOutcome = when {
        failure == Failure.DENIED -> WriteOutcome.DENIED
        failure == null && acknowledged -> WriteOutcome.ACCEPTED
        else -> WriteOutcome.UNCONFIRMED
    }

    class ResponseTooLarge : IOException()
    class DeadlineExceeded : IOException()

    /** No partial or truncated success, even when no Content-Length is supplied. */
    fun readBounded(stream: InputStream, limit: Int, expired: () -> Boolean): ByteArray {
        require(limit > 0)
        val out = ByteArrayOutputStream(minOf(limit, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            if (expired()) throw DeadlineExceeded()
            val count = stream.read(buffer, 0, minOf(buffer.size, limit - out.size() + 1))
            if (expired()) throw DeadlineExceeded()
            if (count < 0) return out.toByteArray()
            if (count > limit - out.size()) throw ResponseTooLarge()
            if (count == 0) continue
            out.write(buffer, 0, count)
        }
    }
}
