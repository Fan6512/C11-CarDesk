package com.cardesk.launcher.vehicle.leap

import android.util.Log
import android.os.SystemClock
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One ADB connection to the head unit's own adbd, with several streams multiplexed over it.
 *
 * A car head unit runs exactly one adbd and it accepts a single host connection, so a long-lived
 * `logcat` stream and the occasional `am start` have to share the same socket. Everything here is
 * one reader thread decoding the 24-byte header + payload frames and handing each one to the stream
 * that owns it (frames carry our local id in `arg1`).
 *
 * The ADB wire format and RSA material live in [AdbProtocol]; the signing key in [AdbKeyStore].
 */
class AdbLink(
    private val keys: AdbKeyStore.AdbKeys,
    private val host: String = "127.0.0.1",
    private val port: Int = 5555,
) : Closeable {

    @Volatile private var socket: Socket? = null
    private val disposed = AtomicBoolean(false)
    private var input: InputStream? = null
    private var output: OutputStream? = null

    private val ids = AtomicInteger(1)
    private val streams = ConcurrentHashMap<Int, Stream>()
    private val writeLock = Any()
    private var reader: Thread? = null

    @Volatile
    private var alive = false

    /** Why the last attempt did not end in a usable link; already readable by the UI. */
    @Volatile
    var lastError: String = ""
        private set

    val isAlive: Boolean get() = alive
    fun fingerprint(): String = keys.fingerprint
    fun publicKeyLine(): String = keys.publicKeyLine

    /** What one [connect] attempt ended up as. */
    enum class Outcome {
        /** Handshake done, `shell` usable. */
        CONNECTED,

        /** The car is showing its authorisation dialog; the key may be accepted a moment later. */
        WAITING,

        /** Port closed, protocol refused, or the socket died. */
        FAILED,
    }

    /**
     * One attempt at connect + authenticate.
     *
     * An unknown key does not produce an error: adbd asks for the public key, forwards it to the
     * framework, and then *blocks* until a human taps the dialog on the car screen. Our previous
     * six-second read timeout cut the socket long before anyone could reach the screen, which is
     * why every attempt looked like "connection refused" while the prompt kept reappearing. The
     * reference implementation waits ninety seconds there; this waits [promptWaitMs] per attempt and
     * then simply reconnects — once the key has been written to `adb_keys`, the next handshake
     * succeeds through the signature path with no dialog at all.
     *
     * [onWaiting] fires the instant the key leaves the device, so the UI can tell the driver what to
     * tap instead of spinning.
     */
    fun connect(promptWaitMs: Long = 25_000, wanted: () -> Boolean = { true }, onWaiting: (() -> Unit)? = null): Outcome {
        closeQuietly()
        lastError = ""
        if (disposed.get() || !wanted()) return fail("连接已取消")
        val deadline = SystemClock.elapsedRealtime() + promptWaitMs
        try {
            val s = Socket()
            socket = s
            if (disposed.get() || !wanted()) return fail("连接已取消")
            s.connect(InetSocketAddress(host, port), minOf(TCP_CONNECT_MS.toLong(), (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)).toInt())
            // Short reads while handshaking so a cancel on the car side is noticed promptly; the
            // timeout is switched off again the moment the link is live (see finishHandshake).
            s.soTimeout = READ_SLICE_MS
            s.tcpNoDelay = true
            s.receiveBufferSize = 256 * 1024
            if (disposed.get() || !wanted()) return fail("连接已取消")
            input = s.getInputStream()
            output = s.getOutputStream()

            write(AdbProtocol.A_CNXN, AdbProtocol.A_VERSION, AdbProtocol.A_MAX_DATA, "host::\u0000".toByteArray())

            var keySentAt = -1L
            var signatureTried = false

            while (SystemClock.elapsedRealtime() < deadline && !disposed.get() && wanted()) {
                val msg = try {
                    readOne()
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } ?: return fail("车机断开了连接")

                when (msg.command) {
                    AdbProtocol.A_CNXN -> {
                        if (disposed.get() || !wanted()) return fail("连接已取消")
                        finishHandshake()
                        Log.i(TAG, "ADB 已连接")
                        return Outcome.CONNECTED
                    }

                    AdbProtocol.A_AUTH -> when (msg.arg0) {
                        AdbProtocol.AUTH_TYPE_TOKEN -> {
                            val token = msg.data
                            if (!signatureTried && token != null && keySentAt < 0L) {
                                // Already-authorized key: sign the challenge, no dialog involved.
                                signatureTried = true
                                runCatching { AdbProtocol.signToken(keys.keyPair.private, token) }
                                    .getOrNull()
                                    ?.let { write(AdbProtocol.A_AUTH, AdbProtocol.AUTH_TYPE_SIGNATURE, 0, it) }
                            } else if (keySentAt < 0L && !disposed.get() && wanted()) {
                                // One system prompt per explicit request. Never re-prompt on cancel.
                                sendPublicKey()
                                keySentAt = SystemClock.elapsedRealtime()
                                onWaiting?.invoke()
                            }
                        }

                        AdbProtocol.AUTH_TYPE_RSA_PUBLIC -> {
                            if (keySentAt < 0L && !disposed.get() && wanted()) {
                                sendPublicKey()
                                keySentAt = SystemClock.elapsedRealtime()
                                onWaiting?.invoke()
                            }
                        }

                        else -> Unit
                    }

                    else -> Log.d(TAG, "握手期忽略帧 0x%08x".format(msg.command))
                }
            }

            if (disposed.get() || (SystemClock.elapsedRealtime() < deadline && !wanted())) return fail("连接已取消")
            return if (keySentAt >= 0L) {
                closeQuietly()
                lastError = "已发出授权请求，车机上没有确认"
                Log.i(TAG, lastError)
                Outcome.WAITING
            } else {
                fail("认证超时")
                Outcome.FAILED
            }
        } catch (t: Throwable) {
            fail(t.message ?: t.javaClass.simpleName)
            return Outcome.FAILED
        }
    }

    private fun sendPublicKey() {
        write(
            AdbProtocol.A_AUTH,
            AdbProtocol.AUTH_TYPE_RSA_PUBLIC,
            0,
            keys.publicKeyLine.toByteArray() + 0x00.toByte(),
        )
    }

    /**
     * A handshake that never asks for permission: if the key is already in `adb_keys` this returns
     * an authenticated link, otherwise the socket is closed and false comes back with no dialog left
     * on the car screen. [lastError] tells whether the port was closed or the key was rejected.
     */
    fun connectQuiet(timeoutMs: Int = 2_500, wanted: () -> Boolean = { true }): Boolean {
        closeQuietly()
        lastError = ""
        if (disposed.get() || !wanted()) return false
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var refusedAuth = false
        return try {
            val s = Socket()
            socket = s
            if (disposed.get() || !wanted()) { closeQuietly(); return false }
            try {
                s.connect(InetSocketAddress(host, port), minOf(TCP_CONNECT_MS, timeoutMs.coerceAtLeast(1)))
            } catch (e: Throwable) {
                lastError = "5555 端口未监听（adbd 未就绪）"
                closeQuietly()
                return false
            }
            s.soTimeout = timeoutMs
            s.tcpNoDelay = true
            if (disposed.get() || !wanted()) { closeQuietly(); return false }
            input = s.getInputStream()
            output = s.getOutputStream()

            write(AdbProtocol.A_CNXN, AdbProtocol.A_VERSION, AdbProtocol.A_MAX_DATA, "host::\u0000".toByteArray())

            var toldSignature = false
            repeat(4) {
                if (disposed.get() || !wanted() || SystemClock.elapsedRealtime() >= deadline) {
                    closeQuietly()
                    lastError = "连接已取消或超时"
                    return false
                }
                s.soTimeout = minOf(timeoutMs.toLong(), (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)).toInt()
                val msg = readOne() ?: run {
                    if (!toldSignature) lastError = "端口开着但没握手（非 adbd？）"
                    return false
                }
                when {
                    msg.command == AdbProtocol.A_CNXN -> {
                        if (disposed.get() || !wanted()) { closeQuietly(); return false }
                        finishHandshake()
                        return true
                    }

                    msg.command == AdbProtocol.A_AUTH && msg.arg0 == AdbProtocol.AUTH_TYPE_TOKEN &&
                        msg.data != null -> {
                        if (toldSignature) {
                            // 已经交过签名还被要 token：adbd 不认这把 key（adb_keys 里没有）。
                            refusedAuth = true
                            closeQuietly()
                            lastError = "未授权（adb_keys 里没有本机公钥）"
                            return false
                        }
                        toldSignature = true
                        runCatching { AdbProtocol.signToken(keys.keyPair.private, msg.data!!) }
                            .getOrNull()
                            ?.let { write(AdbProtocol.A_AUTH, AdbProtocol.AUTH_TYPE_SIGNATURE, 0, it) }
                    }

                    else -> {
                        closeQuietly()
                        return false
                    }
                }
            }
            closeQuietly()
            if (lastError.isEmpty()) lastError = if (refusedAuth) "未授权" else "握手无响应"
            false
        } catch (t: Throwable) {
            closeQuietly()
            if (lastError.isEmpty()) lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
            false
        }
    }

    /**
     * Switches the socket to blocking reads. Without this the reader thread inherited the handshake
     * timeout and killed the whole link after six idle seconds — a `logcat` stream that goes quiet
     * for a moment was enough to trigger a reconnect loop.
     */
    private fun finishHandshake() {
        runCatching { socket?.soTimeout = 0 }
        alive = true
        startReader()
    }

    /** Runs a command to completion and returns stdout. Never throws. */
    fun shell(command: String, timeoutMs: Long = 8_000): String {
        if (!alive) return ""
        val stream = openStream("shell:$command") ?: return ""
        val out = StringBuilder()
        val buffer = ByteArray(16 * 1024)
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (System.currentTimeMillis() < deadline) {
                val n = stream.read(buffer, minOf(500L, deadline - System.currentTimeMillis()).coerceAtLeast(50L))
                if (n < 0) break
                if (n > 0) out.append(String(buffer, 0, n, Charsets.UTF_8))
            }
        } catch (_: Throwable) {
        } finally {
            stream.close()
        }
        return out.toString()
    }

    /**
     * Connection identity/readback path only: OPEN, response and cleanup share one
     * monotonic budget. A blocked socket is closed rather than returning partial output.
     */
    internal fun shellWithin(command: String, deadline: IoDeadline): String? =
        withinIoDeadline(deadline, { close() }) {
            if (!alive || deadline.remaining() <= 0L) return@withinIoDeadline null
            val stream = openStream("shell:$command", minOf(6_000L, deadline.remaining()))
                ?: return@withinIoDeadline null
            try {
                val out = StringBuilder()
                val buffer = ByteArray(16 * 1024)
                while (deadline.remaining() > 0L && alive) {
                    val n = stream.read(buffer, minOf(500L, deadline.remaining()))
                    if (n < 0) return@withinIoDeadline out.toString().takeIf { alive }
                    if (n > 0) {
                        if (out.length + n > 64 * 1024) return@withinIoDeadline null
                        out.append(String(buffer, 0, n, Charsets.UTF_8))
                    }
                }
                null
            } finally {
                stream.close()
            }
        }

    /**
     * Opens a `shell:` stream — one command, its stdout as bytes.
     *
     * The `shell:` prefix is not decoration: adbd treats the OPEN payload as a *service name*, so a
     * bare `id -u` matches no service and the stream is closed instantly. That is why every command
     * used to come back empty and the link kept being thrown away and re-prompted.
     */
    fun shellStream(command: String, handshakeMs: Long = 6_000): Stream? =
        openStream("shell:$command", handshakeMs)

    /** Opens a long-lived stream by raw service name (e.g. `shell,raw:exec …`). */
    fun openStream(command: String, handshakeMs: Long = 6_000): Stream? {
        if (!alive) return null
        val localId = ids.getAndIncrement()
        val stream = Stream(localId)
        streams[localId] = stream
        return try {
            write(AdbProtocol.A_OPEN, localId, 0, command.toByteArray() + 0x00.toByte())
            if (!stream.opened.await(handshakeMs, TimeUnit.MILLISECONDS)) {
                streams.remove(localId)
                stream.finish()
                Log.w(TAG, "流打开超时: $command")
                null
            } else if (stream.failed) {
                streams.remove(localId)
                null
            } else {
                stream
            }
        } catch (t: Throwable) {
            streams.remove(localId)
            null
        }
    }

    private fun startReader() {
        val thread = Thread({ readLoop() }, "adb-reader")
        thread.isDaemon = true
        reader = thread
        thread.start()
    }

    private fun readLoop() {
        try {
            while (alive) {
                val msg = readOne() ?: break
                when (msg.command) {
                    AdbProtocol.A_OKAY -> streams[msg.arg1]?.let {
                        it.remoteId = msg.arg0
                        it.opened.countDown()
                    }

                    AdbProtocol.A_WRTE -> {
                        val payload = msg.data ?: ByteArray(0)
                        streams[msg.arg1]?.offer(payload)
                        // Every chunk is acknowledged, otherwise adbd stops sending.
                        write(AdbProtocol.A_OKAY, msg.arg1, msg.arg0)
                    }

                    AdbProtocol.A_CLSE -> streams.remove(msg.arg1)?.let {
                        it.remoteId = msg.arg0
                        it.finish()
                        it.opened.countDown()
                    }

                    AdbProtocol.A_CNXN -> Unit
                    else -> Log.d(TAG, "忽略帧 0x%08x".format(msg.command))
                }
            }
        } catch (e: EOFException) {
            Log.i(TAG, "ADB 连接结束")
        } catch (t: Throwable) {
            Log.w(TAG, "读线程退出: ${t.message}")
        } finally {
            alive = false
            streams.values.forEach {
                it.finish()
                it.opened.countDown()
            }
            streams.clear()
        }
    }

    private fun readOne(): AdbProtocol.Message? {
        val header = ByteArray(AdbProtocol.HEADER_SIZE)
        if (!readFully(header)) return null
        val parsed = AdbProtocol.decodeHeader(header) ?: throw IllegalStateException("消息头无效")
        val data = if (parsed.dataLen > 0) {
            val payload = ByteArray(parsed.dataLen)
            if (!readFully(payload)) return null
            payload
        } else {
            null
        }
        return AdbProtocol.Message(parsed.command, parsed.arg0, parsed.arg1, data)
    }

    private fun readFully(target: ByteArray): Boolean {
        val stream = input ?: return false
        var offset = 0
        while (offset < target.size) {
            val n = stream.read(target, offset, target.size - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun write(command: Int, arg0: Int, arg1: Int, payload: ByteArray? = null) {
        val out = output ?: throw IllegalStateException("ADB 未连接")
        val frame = AdbProtocol.encodeMessage(command, arg0, arg1, payload)
        synchronized(writeLock) {
            out.write(frame)
            out.flush()
        }
    }

    private fun fail(why: String): Outcome {
        lastError = why
        Log.w(TAG, "ADB 连接失败: $why")
        closeQuietly()
        return Outcome.FAILED
    }

    override fun close() {
        disposed.set(true)
        alive = false
        closeQuietly()
    }

    private fun closeQuietly() {
        socket?.let { runCatching { it.close() } }
        socket = null
        input = null
        output = null
    }

    /** A single ADB stream: a queue of chunks fed by the reader thread. */
    inner class Stream(val localId: Int) {
        @Volatile
        var remoteId = 0
        @Volatile
        var failed = false
        private val closed = AtomicBoolean(false)
        private val chunks = LinkedBlockingQueue<ByteArray>()
        private var pending: ByteArray? = null
        private var pendingOffset = 0
        val opened = CountDownLatch(1)

        fun offer(data: ByteArray) {
            if (data.isNotEmpty()) chunks.offer(data)
        }

        fun finish() {
            closed.set(true)
        }

        /**
         * Reads up to [buffer].size bytes, blocking at most [waitMs]. Returns -1 at end of stream,
         * 0 when the wait elapsed with nothing to hand back.
         */
        fun read(buffer: ByteArray, waitMs: Long = 1_000): Int {
            pending?.let { chunk ->
                val take = minOf(buffer.size, chunk.size - pendingOffset)
                System.arraycopy(chunk, pendingOffset, buffer, 0, take)
                pendingOffset += take
                if (pendingOffset >= chunk.size) {
                    pending = null
                    pendingOffset = 0
                }
                return take
            }
            val next = chunks.poll(waitMs, TimeUnit.MILLISECONDS)
            if (next == null) return if (closed.get()) -1 else 0
            val take = minOf(buffer.size, next.size)
            System.arraycopy(next, 0, buffer, 0, take)
            if (take < next.size) {
                pending = next
                pendingOffset = take
            }
            return take
        }

        /** Reads until the stream ends or the deadline passes, appending into [sink]. */
        fun drain(sink: Appendable, deadlineMs: Long) {
            val buffer = ByteArray(8 * 1024)
            while (System.currentTimeMillis() < deadlineMs) {
                val n = read(buffer, 300)
                if (n < 0) return
                if (n > 0) sink.append(String(buffer, 0, n, Charsets.UTF_8))
            }
        }

        fun close() {
            if (closed.compareAndSet(false, true)) {
                streams.remove(localId)
                runCatching { write(AdbProtocol.A_CLSE, localId, remoteId, null) }
            }
        }
    }

    private companion object {
        const val TAG = "SidesAdb"

        /** Opening the TCP socket itself. A live adbd answers in milliseconds; this is generous. */
        const val TCP_CONNECT_MS = 4_000

        /** Read slice while handshaking: short enough to notice a cancel, long enough to be cheap. */
        const val READ_SLICE_MS = 2_000
    }
}
