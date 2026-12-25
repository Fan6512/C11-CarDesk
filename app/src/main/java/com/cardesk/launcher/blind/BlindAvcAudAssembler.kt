package com.cardesk.launcher.blind

import java.io.ByteArrayOutputStream

/**
 * Conservative shared AVC access-unit assembler for streams with explicit AUD NALs.
 * An AUD boundary is required; we do not infer pictures from NAL type or transport record size.
 * Streams without AUD remain unverified for later parser/codec integration.
 * Start output only at a delimited IDR candidate carrying SPS and PPS. Actual H.264 content,
 * decoding and calibration require an independently verified codec; no surface/API is used.
 */
internal class BlindAvcAudAssembler(
    private val input: BlindEncodedInput,
    private val ticket: BlindEncodedInput.Ticket,
) {
    class AccessUnit internal constructor(
        val ticket: BlindEncodedInput.Ticket,
        val annexB: ByteArray,
        val sampledAtMs: Long,
        val idr: Boolean,
    )

    sealed class Result {
        object Waiting : Result()
        class Unit(val unit: AccessUnit) : Result()
        object Rejected : Result()
    }

    private val limit = BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD
    private var pending = ByteArrayOutputStream()
    private var oldestAt = -1L
    private var lastAt = -1L
    private var lastNumber = -1L
    private var seekingBytes = 0
    private var sawAud = false
    private var sawSps = false
    private var sawPps = false
    private var sawIdr = false
    private var sawNonIdr = false
    private var sawPicture = false
    private var started = false
    private var closed = false

    fun offer(nal: BlindAvcNalStream.Nal, nowMs: Long, evidence: BlindEncodedInput.Evidence): Result {
        if (closed || nal.ticket !== ticket || nal.bytes.size !in 1..limit || nal.sampledAtMs < lastAt || nal.number < 0 || nal.number <= lastNumber ||
            nal.number - lastNumber != 1L ||
            !input.sampleCurrent(ticket, nal.sampledAtMs, nowMs, evidence)) return reject()
        if (oldestAt >= 0 && !input.sampleCurrent(ticket, oldestAt, nowMs, evidence)) return reject()
        lastAt = nal.sampledAtMs
        lastNumber = nal.number
        if (nal.type == 9) {
            if (nal.bytes.size < 2) return reject()
            val previous = if (sawAud && sawPicture) {
                if (sawIdr && sawNonIdr) return reject()
                // Avoid claiming a random non-IDR as a usable first candidate.
                if (started || sawIdr && sawSps && sawPps) {
                    started = true
                    Result.Unit(AccessUnit(ticket, pending.toByteArray(), oldestAt, sawIdr))
                } else Result.Waiting
            } else Result.Waiting
            resetUnit()
            sawAud = true
            oldestAt = nal.sampledAtMs
            if (!append(nal)) return reject()
            return previous
        }

        if (!sawAud) {
            if (seekingBytes > limit - nal.bytes.size) return reject()
            seekingBytes += nal.bytes.size
            return Result.Waiting
        }

        // Unsupported extension/data partition types must not be guessed into an access unit.
        when (nal.type) {
            1 -> { sawPicture = true; sawNonIdr = true }
            5 -> { sawPicture = true; sawIdr = true }
            6, 12 -> Unit // SEI and filler
            7 -> { if (sawPicture) return reject(); sawSps = true }
            8 -> { if (sawPicture) return reject(); sawPps = true }
            else -> return reject()
        }
        if (!append(nal)) return reject()
        return Result.Waiting
    }

    /** Terminal source markers do not certify a final picture boundary; discard pending bytes. */
    fun close() {
        closed = true
        pending = ByteArrayOutputStream()
        oldestAt = -1
        input.close(ticket)
    }

    private fun append(nal: BlindAvcNalStream.Nal): Boolean {
        if (pending.size() > limit - 4 - nal.bytes.size) return false
        pending.write(byteArrayOf(0, 0, 0, 1))
        pending.write(nal.bytes)
        return true
    }

    private fun resetUnit() {
        pending.reset()
        oldestAt = -1
        seekingBytes = 0
        sawAud = false
        sawSps = false
        sawPps = false
        sawIdr = false
        sawNonIdr = false
        sawPicture = false
    }

    private fun reject(): Result {
        close()
        return Result.Rejected
    }
}
