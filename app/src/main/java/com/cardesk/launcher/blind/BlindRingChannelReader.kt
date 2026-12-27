package com.cardesk.launcher.blind

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Positioned reads on already-authorized, already-open regular-file channels only. No path lookup,
 * device acquisition, producer action, permission grant, lease or sample time is inferred here.
 * Caller independently verifies descriptor identity/mapping and bounded read/close beforehand.
 * One synchronous worker; each call reads at most one current slot, never catches up or waits. */
internal class BlindRingChannelReader private constructor(private val head: FileChannel,
    private val slots: List<FileChannel>) : Closeable {
    /** Explicit externally verified storage access contract, not a source session/display permit. */
    data class Contract(val authorizedReadOnly: Boolean = false, val regularStableProducerMapping: Boolean = false,
        val boundedPositionedReadAndClose: Boolean = false) {
        val accepted get() = authorizedReadOnly && regularStableProducerMapping && boundedPositionedReadAndClose
    }
    enum class Reason { Closed, ConcurrentRead, InvalidHeader, InvalidSlot, ChangedDuringRead, SequenceGapOrReset, Io }
    sealed class Result {
        class Stable(val snapshot: Snapshot) : Result()
        object Duplicate : Result() // no data, no new time or record
        class Rejected(val reason: Reason) : Result()
    }
    /** Content and metadata consistency evidence ONLY, not fresh capture, lease or source permission. */
    class Snapshot internal constructor(val sequence: Long, val slot: Int, payload: ByteArray) {
        private val bytes = payload.copyOf()
        val size: Int get() = bytes.size
        val sha256: String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        fun payload(): ByteArray = bytes.copyOf()
        /** Serialize using existing LPR1 data format. No SampleProof or synthetic time is produced. */
        fun lpr1Record(): ByteArray {
            val n = bytes.size
            return byteArrayOf(76,80,82,49,BlindProtocol.LPR1_TYPE_FRAME.toByte(),
                (n ushr 24).toByte(),(n ushr 16).toByte(),(n ushr 8).toByte(),n.toByte())+bytes
        }
    }
    private val reading = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val closeLock = Any()
    private val publishLock = Any()
    @Volatile private var cleanup: Boolean? = null
    private var headSize: Long? = null
    private var lastSequence: Long? = null
    private var lastSnapshot: Snapshot? = null

    fun next(): Result {
        if (closed.get()) return Result.Rejected(Reason.Closed)
        if (!reading.compareAndSet(false,true)) return reject(Reason.ConcurrentRead)
        try { return snapshot() } catch (_: Exception) {
            return reject(if (closed.get()) Reason.Closed else Reason.Io)
        } finally { reading.set(false) }
    }

    private fun snapshot(): Result {
        val hs = head.size()
        if (hs < BlindProtocol.RING_HEAD_BYTES || headSize?.let { it != hs } == true) return reject(Reason.InvalidHeader)
        headSize = hs
        val h1 = exact(head,0,BlindProtocol.RING_HEAD_BYTES)
        val h = BlindProtocol.parseRingHead(h1) ?: return reject(Reason.InvalidHeader)
        if (!h.valid) return reject(Reason.InvalidHeader)
        val h2 = exact(head,0,BlindProtocol.RING_HEAD_BYTES)
        if (!h1.contentEquals(h2) || head.size() != hs) return reject(Reason.ChangedDuringRead)
        val last = lastSequence
        if (last != null) {
            if (h.sequence == last) {
                if (lastSnapshot?.slot != h.slot) return reject(Reason.ChangedDuringRead)
                return if (closed.get()) Result.Rejected(Reason.Closed) else Result.Duplicate
            }
            // Static original helper exits on unsigned decrease. No assumed wrap or historical-slot chase.
            if (h.sequence != last+1L) return reject(Reason.SequenceGapOrReset)
        }
        val slot = slots[h.slot]
        val ss = slot.size()
        if (ss < BlindProtocol.RING_SLOT_LENGTH_BYTES) return reject(Reason.InvalidSlot)
        val len1 = exact(slot,0,BlindProtocol.RING_SLOT_LENGTH_BYTES)
        val n = BlindProtocol.be32(len1,0)
        if (n !in 1..BlindProtocol.RING_MAX_SLOT_BYTES || ss < BlindProtocol.RING_SLOT_LENGTH_BYTES+n.toLong()) return reject(Reason.InvalidSlot)
        val payload = exact(slot,BlindProtocol.RING_SLOT_LENGTH_BYTES.toLong(),n)
        // Extra bounded payload comparison beyond the original helper's length/head checks: do not
        // silently accept same-length in-place changes. Still not a producer atomicity guarantee.
        if (!payload.contentEquals(exact(slot,BlindProtocol.RING_SLOT_LENGTH_BYTES.toLong(),n))) return reject(Reason.ChangedDuringRead)
        val len2 = exact(slot,0,BlindProtocol.RING_SLOT_LENGTH_BYTES)
        if (!len1.contentEquals(len2) || slot.size()!=ss || head.size()!=hs) return reject(Reason.ChangedDuringRead)
        val h3 = exact(head,0,BlindProtocol.RING_HEAD_BYTES)
        if (!h1.contentEquals(h3) || head.size()!=hs || slot.size()!=ss) return reject(Reason.ChangedDuringRead)
        val snapshot = Snapshot(h.sequence,h.slot,payload)
        return synchronized(publishLock) {
            if (closed.get()) Result.Rejected(Reason.Closed) else {
                lastSequence = h.sequence; lastSnapshot = snapshot; Result.Stable(snapshot)
            }
        }
    }

    private fun exact(channel: FileChannel, position: Long, count: Int): ByteArray {
        val bytes = ByteArray(count)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            if (closed.get()) throw IOException("Closed positioned read")
            val before = buffer.position()
            val n = channel.read(buffer,position+before)
            if (n <= 0 || buffer.position()-before != n) throw IOException("Incomplete positioned read")
        }
        return bytes
    }

    /** Current content object of this reader only. Not sample freshness/authorization. */
    fun retained(snapshot: Snapshot): Boolean = synchronized(publishLock) { !closed.get() && lastSnapshot === snapshot }
    /** Only channel close completion, not producer lease release or real source authorization. */
    fun cleanupConfirmed(): Boolean = cleanup == true
    private fun reject(reason: Reason): Result {
        try { close() } catch (_: Exception) { /* cleanupConfirmed remains false */ }
        return Result.Rejected(reason)
    }
    override fun close() {
        closed.set(true)
        synchronized(publishLock) { lastSnapshot = null }
        synchronized(closeLock) {
            if (cleanup == null) {
                var ok = true
                for (channel in listOf(head)+slots) {
                    try { channel.close() } catch (_: Exception) { ok = false }
                }
                cleanup = ok
            }
            if (cleanup != true) throw IOException("Ring channel cleanup unconfirmed")
        }
    }
    companion object {
        /** Unknown/false contract or invalid mapping: no ownership transfer, reads, opens or closes. */
        fun open(head: FileChannel, slots: List<FileChannel>, contract: Contract): BlindRingChannelReader? {
            if (!contract.accepted || slots.size != BlindProtocol.RING_SLOTS_AROUND) return null
            val all = listOf(head)+slots
            val unique = Collections.newSetFromMap(IdentityHashMap<FileChannel,Boolean>())
            if (all.any { !it.isOpen || !unique.add(it) }) return null
            return BlindRingChannelReader(head,slots.toList())
        }
    }
}
