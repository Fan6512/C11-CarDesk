package com.cardesk.launcher.blind

import java.io.ByteArrayOutputStream

/**
 * Normalize complete AVC NALs from accepted in-memory transport records. Ring payloads can split
 * a prefix or NAL at any byte; side records contain one or more complete Annex-B NALs. Neither path emits a
 * decoded picture. The oldest byte in a unit retains its actual sample evidence, not the arrival
 * time of the next delimiter. This object belongs to one ticket and is discarded on any failure.
 */
internal class BlindAvcNalStream(
    private val input: BlindEncodedInput,
    private val ticket: BlindEncodedInput.Ticket,
) {
    class Nal internal constructor(
        val ticket: BlindEncodedInput.Ticket,
        val bytes: ByteArray,
        val sampledAtMs: Long,
        val number: Long,
    ) {
        val type: Int get() = bytes[0].toInt() and 0x1f
        fun annexB(): ByteArray = byteArrayOf(0, 0, 0, 1) + bytes
    }

    sealed class Result {
        class Units(val units: List<Nal>) : Result()
        object Rejected : Result()
    }

    private val limit = BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD
    private var pending = ByteArrayOutputStream()
    private var seenPrefix = false
    private var zeros = 0
    private var zerosAt = -1L
    private var oldestAt = -1L
    private var skipped = 0
    private var ordinal = -1L
    private var nextNumber = 0L
    private var closed = false

    fun offer(chunk: BlindEncodedInput.Result.Encoded, nowMs: Long, evidence: BlindEncodedInput.Evidence): Result {
        if (closed || chunk.ticket !== ticket || chunk.ordinal < 0 ||
            ordinal >= 0 && (chunk.ordinal <= ordinal || chunk.ordinal - ordinal != 1L) ||
            !input.sampleCurrent(ticket, chunk.sampledAtMs, nowMs, evidence)) return reject()
        if (chunk.bytes.isEmpty() || chunk.bytes.size > limit) return reject()
        ordinal = chunk.ordinal
        if (ticket.route != BlindEncodedInput.Route.RING_GRID) {
            val nals = chunk.oemNals ?: return reject()
            if (nals.isEmpty() || nals.size > 1024) return reject()
            val units = ArrayList<Nal>(nals.size)
            for (raw in nals) {
                if (!validHeader(raw)) return reject()
                units.add(numbered(raw.copyOf(),chunk.sampledAtMs) ?: return reject())
            }
            return Result.Units(units)
        }

        if (oldestAt >= 0 && !input.sampleCurrent(ticket, oldestAt, nowMs, evidence)) return reject()
        if (zerosAt >= 0 && !input.sampleCurrent(ticket, zerosAt, nowMs, evidence)) return reject()
        val units = ArrayList<Nal>()
        for (value in chunk.bytes) {
            when {
                value == 0.toByte() -> {
                    if (zeros == 0) zerosAt = chunk.sampledAtMs
                    if (++zeros > limit) return reject()
                }
                value == 1.toByte() && zeros >= 2 -> {
                    // A prefix confirms the previous NAL boundary. Prefix/trailing zero bytes are not payload.
                    if (seenPrefix && pending.size() > 0) {
                        if (units.size >= 1024 || !input.sampleCurrent(ticket, oldestAt, nowMs, evidence)) return reject()
                        val raw = pending.toByteArray()
                        if (!validHeader(raw)) return reject()
                        units.add(numbered(raw, oldestAt) ?: return reject())
                    }
                    pending.reset()
                    oldestAt = -1L
                    seenPrefix = true
                    zeros = 0
                    zerosAt = -1L
                    skipped = 0
                }
                else -> {
                    if (!seenPrefix) {
                        // The capture may start mid-NAL. Search a bounded prefix; never emit the preamble.
                        if (skipped > limit - zeros - 1) return reject()
                        skipped += zeros + 1
                    } else {
                        if (pending.size() > limit - zeros - 1) return reject()
                        if (oldestAt < 0) oldestAt = if (zeros > 0) zerosAt else chunk.sampledAtMs
                        repeat(zeros) { pending.write(0) }
                        pending.write(value.toInt() and 0xff)
                    }
                    zeros = 0
                    zerosAt = -1L
                }
            }
        }
        return Result.Units(units)
    }

    /** End/EOF does not prove the last captured NAL is complete. Drop it, revoke the session. */
    fun close() {
        closed = true
        pending = ByteArrayOutputStream()
        zeros = 0
        zerosAt = -1
        oldestAt = -1
        input.close(ticket)
    }

    private fun reject(): Result {
        close()
        return Result.Rejected
    }

    private fun numbered(bytes: ByteArray, at: Long): Nal? {
        if (nextNumber == Long.MAX_VALUE) return null
        return Nal(ticket, bytes, at, nextNumber++)
    }

    private fun validHeader(nal: ByteArray): Boolean {
        if (nal.isEmpty()) return false
        val header = nal[0].toInt() and 0xff
        return (header and 0x80) == 0 && (header and 0x1f) in 1..23
    }
}
