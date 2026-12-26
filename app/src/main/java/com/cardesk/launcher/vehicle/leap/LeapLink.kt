package com.cardesk.launcher.vehicle.leap

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Local ADB connection. Only explicit user requests may establish it; readers never reconnect. */
object LeapLink {
    private const val TAG = "LeapLink"
    private const val HOST = "127.0.0.1"
    private const val PORT = 5555
    private const val QUIET_HANDSHAKE_MS = 2_500L
    private const val AUTH_WAIT_MS = 120_000L
    private val fence = AdbConnectionFence<AdbLink>({ it.isAlive }, { runCatching { it.close() } })
    // A cancelled handshake releases this lock before any subsequent handshake starts.
    private val handshakeLock = ReentrantLock()

    @Volatile
    var fingerprint: String = ""
        private set
    private var keys: AdbKeyStore.AdbKeys? = null // only under handshakeLock

    fun snapshot(): AdbConnectionSnapshot = fence.snapshot()
    val state: AdbConnectionPhase get() = snapshot().state
    val detail: String get() = snapshot().detail
    val shellUid: String get() = snapshot().shellUid
    val lastQuietError: String get() = snapshot().failure

    fun link(): AdbLink? = fence.live()
    fun connected(): Boolean = snapshot().state == AdbConnectionPhase.READY
    fun revive() = Unit

    /** Bounded quiet connection from an explicit request. Never sends a public key or opens ADB. */
    internal fun ensureForManualRequest(context: Context, timeoutMs: Long = 40_000): Boolean {
        if (connected()) return true
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(0L)
        val ticket = fence.begin("正在连接已有 ADB 授权…") ?: return connected()
        var why = "静默连接超时"
        var locked = false
        try {
            locked = handshakeLock.tryLock(remaining(deadline), TimeUnit.MILLISECONDS)
            if (!locked || !wanted(ticket, deadline)) return false
            val prepared = prepareKeys(context.applicationContext) ?: run {
                why = "ADB 密钥不可用"
                return false
            }
            val candidate = AdbLink(prepared, HOST, PORT)
            if (!fence.track(ticket, candidate)) {
                candidate.close()
                return false
            }
            val wait = minOf(QUIET_HANDSHAKE_MS, remaining(deadline)).coerceAtLeast(1L)
            if (!candidate.connectQuiet(wait.toInt()) { wanted(ticket, deadline) }) {
                why = candidate.lastError.ifEmpty { "静默连接未完成" }
                return false
            }
            val uid = readUid(candidate, ticket, deadline)
            if (uid == null) {
                why = "ADB 握手完成，但 shell 身份未确认"
                return false
            }
            return wanted(ticket, deadline) && fence.ready(ticket, candidate, uid)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            why = "连接已取消"
            return false
        } catch (e: Exception) {
            why = "静默连接异常（${e.javaClass.simpleName}）"
            return false
        } finally {
            fence.failed(ticket, why) // no-op if already READY or the generation was cancelled
            if (locked) handshakeLock.unlock()
        }
    }

    internal class AuthorizedConnection internal constructor(private val lease: AdbConnectionLease<AdbLink>) {
        val detail: String get() = lease.status.detail
        fun isCurrent(): Boolean = fence.consume(lease) != null
        // Even after stop/reconnect, the command can only target the captured connection.
        fun shell(command: String, timeoutMs: Long): String? {
            val captured = fence.consume(lease) ?: return null
            val out = captured.shellWithin(command, IoDeadline(SystemClock::elapsedRealtime, timeoutMs))
            return out?.takeIf { fence.consume(lease) === captured }
        }
    }

    internal fun authorizedConnection(): AuthorizedConnection? =
        fence.lease()?.let(::AuthorizedConnection)

    /** Explicit request; the existing Android authorization dialog remains authoritative. */
    internal fun authorizeOnce(
        context: Context,
        onProgress: (String) -> Unit = {},
        onDone: (AuthorizedConnection?, String) -> Unit = { _, _ -> },
    ) {
        authorizedConnection()?.let { lease ->
            onDone(lease, lease.detail)
            return
        }
        val ticket = fence.begin("正在连接 ADB…") ?: run {
            onDone(null, "正在连接或等待授权，请稍候")
            return
        }
        val app = context.applicationContext
        Thread({
            val deadline = SystemClock.elapsedRealtime() + AUTH_WAIT_MS
            var locked = false
            var why = "授权未完成或已取消"
            var ok = false
            try {
                locked = handshakeLock.tryLock(remaining(deadline), TimeUnit.MILLISECONDS)
                if (locked && wanted(ticket, deadline)) {
                    val prepared = prepareKeys(app)
                    if (prepared == null) {
                        why = "ADB 密钥不可用"
                    } else {
                        val candidate = AdbLink(prepared, HOST, PORT)
                        if (fence.track(ticket, candidate)) {
                            onProgress("正在连接已有 ADB 服务…")
                            val outcome = candidate.connect(remaining(deadline), { wanted(ticket, deadline) }) {
                                if (wanted(ticket, deadline)) onProgress("请在系统授权窗口确认或取消")
                            }
                            when (outcome) {
                                AdbLink.Outcome.CONNECTED -> {
                                    val uid = readUid(candidate, ticket, deadline)
                                    if (uid == null) why = "ADB 握手完成，但 shell 身份未确认"
                                    else if (wanted(ticket, deadline)) {
                                        ok = fence.ready(ticket, candidate, uid)
                                        if (ok) why = "授权连接已确认（uid=$uid）"
                                    }
                                }
                                AdbLink.Outcome.WAITING -> why = "系统授权未在时限内确认，请手动重试"
                                AdbLink.Outcome.FAILED -> why = candidate.lastError.ifEmpty { "系统连接未完成" }
                            }
                        } else candidate.close()
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                why = "连接已取消"
            } catch (e: Exception) {
                why = "授权连接异常（${e.javaClass.simpleName}）"
                Logx.w(LogTags.VEHICLE, "ADB 授权连接异常", e)
            } finally {
                if (!ok && !fence.active(ticket)) why = "连接已取消或失效"
                fence.failed(ticket, why)
                if (locked) handshakeLock.unlock()
            }
            // Both the generation and its displayed status are captured atomically.
            val lease = if (ok) fence.lease(ticket)?.let(::AuthorizedConnection) else null
            onDone(lease, lease?.detail ?: if (ok) "连接已取消或失效" else why)
            if (lease?.isCurrent() == true) runCatching { LeapIo.refreshChannelLocks() }
        }, "leap-adb-auth").apply { isDaemon = true }.start()
    }

    fun stop() = fence.stop()

    fun shell(command: String, timeoutMs: Long = 8_000): String =
        link()?.shell(command, timeoutMs) ?: ""

    private fun remaining(deadline: Long): Long =
        (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    private fun wanted(ticket: Long, deadline: Long): Boolean =
        fence.active(ticket) && remaining(deadline) > 0L

    private fun readUid(candidate: AdbLink, ticket: Long, deadline: Long): String? {
        if (!wanted(ticket, deadline)) return null
        val uid = runCatching {
            candidate.shellWithin("id -u", IoDeadline(SystemClock::elapsedRealtime, 5_000L, deadline))
        }.getOrNull().orEmpty().trim()
        return uid.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } && wanted(ticket, deadline) }
    }

    private fun prepareKeys(app: Context): AdbKeyStore.AdbKeys? {
        keys?.let { return it }
        return try {
            AdbKeyStore(File(app.filesDir, "adb")).loadOrGenerate().also {
                keys = it
                fingerprint = it.fingerprint
            }
        } catch (e: Exception) {
            Log.e(TAG, "密钥准备失败", e)
            null
        }
    }
}
