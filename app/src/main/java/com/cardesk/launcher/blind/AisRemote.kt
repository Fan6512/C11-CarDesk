package com.cardesk.launcher.blind

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Serial worker owns the read mapping. Independent monitor requests STOP even if drawing stalls. */
internal class AisRemote(private val context: Context, private val lease: AisSession.Lease) {
    private val messages = ArrayBlockingQueue<Message>(12)
    private val disconnected = AtomicBoolean()
    private val stopped = AtomicBoolean()
    @Volatile private var remote: Messenger? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (name == ComponentName(context, AisCaptureService::class.java) && remote == null)
                remote = Messenger(binder)
            else disconnected.set(true)
        }
        override fun onServiceDisconnected(name: ComponentName) { disconnected.set(true) }
        override fun onBindingDied(name: ComponentName) { disconnected.set(true) }
        override fun onNullBinding(name: ComponentName) { disconnected.set(true) }
    }

    /** active and parkedAndClear must be thread-safe, bounded, and fail closed. */
    fun run(deadline: Long, active: () -> Boolean, withdraw: () -> Unit, display: (Int, IntArray) -> Unit): AisSession.End {
        check(Looper.myLooper() != Looper.getMainLooper())
        val marker = File(context.noBackupFilesDir, "ais.pending")
        if (!active() || !marker.createNewFile()) return AisSession.End.BLOCKED
        val receipts = AisReceipts()
        var bound = false
        var claimed = false
        var known = false
        var attempted = false
        var failed = false
        var channel: AisFrameChannel? = null
        var memory: SharedMemory? = null
        val monitor = HandlerThread("ais839-monitor")
        var sendStop: (() -> Unit)? = null
        try {
            claimed = lease.acquire()
            known = true
            if (claimed && active() && lease.parkedAndClear()) {
                bound = context.bindService(Intent(context, AisCaptureService::class.java), connection,
                    Context.BIND_AUTO_CREATE)
                check(bound)
                val wait = minOf(deadline, SystemClock.elapsedRealtime() + 2500)
                while (remote == null && !disconnected.get() && active() &&
                    SystemClock.elapsedRealtime() < wait) Thread.sleep(20)
                val service = checkNotNull(remote)
                monitor.start()
                val handler = Handler(monitor.looper) { m ->
                    if (m.sendingUid != Process.myUid() || !messages.offer(Message.obtain(m)))
                        disconnected.set(true)
                    true
                }
                val reply = Messenger(handler)
                fun send(what: Int, data: Bundle = Bundle()) {
                    service.send(Message.obtain(null, what).apply { replyTo = reply; this.data = data })
                }
                fun valid() = !stopped.get() && !disconnected.get() &&
                    SystemClock.elapsedRealtime() < deadline && active() && lease.parkedAndClear()
                fun stop() {
                    if (stopped.compareAndSet(false, true)) {
                        runCatching { withdraw() }
                        runCatching { send(AisWire.STOP) }.onFailure { disconnected.set(true) }
                    }
                }
                sendStop = ::stop
                val buffer = SharedMemory.create("C11-AIS", AisFrames.BYTES)
                memory = buffer
                val reader = AisFrameChannel(buffer, service, reply)
                channel = reader
                check(valid())
                attempted = true
                send(AisWire.START, Bundle().apply {
                    putParcelable("buffer", buffer)
                    putLong("visibility", AisWire.BOTH)
                    putLong("deadline", deadline)
                })
                handler.post(object : Runnable {
                    override fun run() {
                        if (!runCatching { valid() }.getOrDefault(false)) stop()
                        else handler.postDelayed(this, 100)
                    }
                })
                var ready = false
                var stopBy = Long.MAX_VALUE
                while (!disconnected.get()) {
                    if (stopped.get() && stopBy == Long.MAX_VALUE)
                        stopBy = SystemClock.elapsedRealtime() + AisWire.STOP_LIMIT
                    if (SystemClock.elapsedRealtime() >= minOf(stopBy, deadline + AisWire.STOP_LIMIT)) break
                    val msg = messages.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    try {
                        when (msg.what) {
                            AisWire.READY -> { check(!ready); ready = true }
                            AisWire.FRAME -> {
                                check(ready)
                                reader.frame(msg, { if (valid()) AisWire.BOTH else null }, display)
                            }
                            AisWire.FAILED -> { failed = true; stop() }
                            AisWire.RELEASE -> { stop(); receipts.release(msg.arg1) }
                            AisWire.FINISHED -> { receipts.finish(msg.arg1); break }
                            else -> error("Unexpected AIS message")
                        }
                    } finally { msg.recycle() }
                }
            }
        } catch (_: Exception) {
            failed = true
        } finally {
            if (attempted) sendStop?.invoke()
            monitor.quitSafely()
            runCatching { channel?.close() }.onFailure { known = false }
            runCatching { memory?.close() }.onFailure { known = false }
            if (bound) runCatching { context.unbindService(connection) }.onFailure { known = false }
            if (known && (!attempted || receipts.confirmed) &&
                (!claimed || runCatching { lease.releaseConfirmed() }.getOrDefault(false))) {
                known = marker.delete()
            } else known = false
        }
        return when {
            !known -> AisSession.End.UNCONFIRMED
            failed -> AisSession.End.FAILED
            !attempted -> AisSession.End.BLOCKED
            else -> AisSession.End.STOPPED
        }
    }
}
