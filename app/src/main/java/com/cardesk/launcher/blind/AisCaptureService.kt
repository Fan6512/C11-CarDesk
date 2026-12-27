package com.cardesk.launcher.blind

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.*
import android.provider.Settings
import com.cardesk.launcher.blind.AisWire.ACK
import com.cardesk.launcher.blind.AisWire.START
import com.cardesk.launcher.blind.AisWire.STOP
import com.leaplay.blindassistant.LegacyAisNative
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Bound only by the private parked build. No ADB, permission acquisition or vehicle commands. */
class AisCaptureService : Service() {
    private val main = Handler(Looper.getMainLooper())
    // Android can recreate the Service in the same process before an old worker exits.
    // Main-looper confinement makes registration and watchdog identity checks atomic.
    private companion object {
        val owner = AisWorkerSlot<Capture>()
    }
    private var current: Capture? = null
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { m ->
        if (m.sendingUid == Process.myUid() && m.replyTo != null) receive(m)
        true
    })

    override fun onBind(intent: Intent): IBinder? {
        if (Build.VERSION.SDK_INT != 28 || Application.getProcessName() != "$packageName:ais839" ||
            packageManager.getPackagesForUid(Process.myUid())?.singleOrNull() != packageName ||
            BlindSourcePlan.observeFirmware(28, Build.FINGERPRINT, Build.VERSION.INCREMENTAL,
                Build.SUPPORTED_ABIS.toList()) != BlindSourcePlan.FirmwareObservation.AIS_CANDIDATE
        ) return null
        return endpoint.binder
    }

    override fun onUnbind(intent: Intent): Boolean { current?.stop(); return false }
    override fun onDestroy() { current?.stop(); super.onDestroy() }

    private fun receive(m: Message) {
        val peer = m.replyTo
        if (m.what == START) {
            val memory = m.data.getParcelable<SharedMemory>("buffer") ?: return
            val until = m.data.getLong("deadline")
            val remaining = AisWire.remaining(until, SystemClock.elapsedRealtime())
            if (owner.current != null || memory.size != AisFrames.BYTES ||
                m.data.getLong("visibility") != AisWire.BOTH ||
                remaining == null ||
                !File(noBackupFilesDir, "ais.pending").isFile) {
                memory.close()
                return
            }
            val capture = Capture(peer, memory, until)
            check(owner.reserve(capture))
            current = capture
            try {
                peer.binder.linkToDeath(capture, 0)
                main.postDelayed({ if (owner.current === capture) capture.stop() },
                    (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                Thread(capture, "ais839-read").start()
            } catch (_: Exception) {
                memory.close()
                owner.finish(capture, clean = true) // thread did not start
                current = null
            }
            return
        }
        val capture = current ?: return
        if (capture.peer.binder != peer.binder) return
        when (m.what) {
            STOP -> capture.stop()
            ACK -> if (!capture.acks.offer(m.arg1 to m.data.getLong("sequence"))) capture.stop()
        }
    }

    private inner class Capture(val peer: Messenger, val memory: SharedMemory, val deadline: Long) :
        Runnable, IBinder.DeathRecipient {
        val acks = ArrayBlockingQueue<Pair<Int, Long>>(1)
        @Volatile private var stopped = false
        override fun binderDied() { main.post { stop() } }

        fun stop() {
            if (stopped) return
            stopped = true
            acks.offer(-1 to -1L)
            main.postDelayed({
                if (owner.current === this && Application.getProcessName() == "$packageName:ais839") {
                    Process.killProcess(Process.myPid())
                }
            }, AisWire.STOP_LIMIT)
        }

        private fun active() = !stopped && peer.binder.isBinderAlive &&
            SystemClock.elapsedRealtime() < deadline &&
            Settings.Global.getString(contentResolver, "driverecord_state") == "0"

        private fun send(what: Int, arg: Int = 0, seq: Long = 0) {
            peer.send(Message.obtain(null, what, arg, 0).apply {
                data = Bundle().apply { putLong("sequence", seq); putLong("visibility", AisWire.BOTH) }
            })
        }

        override fun run() {
            var handle = 0L
            var safe = true
            var mapping: java.nio.ByteBuffer? = null
            try {
                val write = memory.mapReadWrite()
                mapping = write
                val frames = AisFrames(write, write.asReadOnlyBuffer())
                LegacyAisNative.load()
                check(active())
                handle = LegacyAisNative.nativeCreate()
                check(handle != 0L && LegacyAisNative.nativeStatus(handle) == 0)
                send(AisWire.READY)
                val seq = LongArray(2)
                var slot = 0
                while (active()) {
                    var copied = false
                    val code = LegacyAisNative.nativeRead(handle, slot) { channel, bytes ->
                        check(channel == slot && !copied)
                        if (!stopped) {
                            frames.copy(channel, bytes)
                            copied = true
                        }
                    }
                    if (code == -10000) safe = false
                    if (!active()) break
                    check(code == 0 && copied)
                    val number = ++seq[slot]
                    send(AisWire.FRAME, slot, number)
                    val ack = acks.poll(1500, TimeUnit.MILLISECONDS)
                    if (stopped) break
                    check(ack == (slot to number))
                    slot = 1 - slot
                }
            } catch (_: Throwable) {
                runCatching { send(AisWire.FAILED) }
            } finally {
                val cleanup = AisLocalCleanup.complete(safe,
                    unmap = { mapping?.let { SharedMemory.unmap(it) } },
                    nativeClose = { if (handle != 0L) LegacyAisNative.nativeClose(handle) else -1 },
                    memoryClose = { memory.close() })
                val result = cleanup.releaseCode
                val clean = cleanup.clean
                if (cleanup.unmapResult.isFailure) runCatching { send(AisWire.FAILED) }
                main.post {
                    if (!owner.finish(this, clean)) return@post
                    runCatching { peer.binder.unlinkToDeath(this, 0) }
                    current = null
                    runCatching {
                        send(AisWire.RELEASE, result)
                        send(AisWire.FINISHED, if (clean) 1 else 0)
                    }
                    // No new worker may enter this process after an uncertain native exit.
                    // The existing watchdog tears down only :ais839; the parent's durable
                    // marker is retained even after process death.
                    if (!clean) stop()
                }
            }
        }
    }
}
