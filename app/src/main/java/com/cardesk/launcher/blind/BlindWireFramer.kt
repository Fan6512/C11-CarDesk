package com.cardesk.launcher.blind

/**
 * Incremental framing for both C11 candidate protocols, not an acquisition adapter.
 * Feed bytes already received via an independently authorized source; the caller must attach
 * actual sample/lease evidence to the complete records before passing to BlindEncodedInput.
 * A framer belongs to one connection. Failure, terminal record or EOF cannot be reset/reused.
 */
internal class BlindWireFramer(private val route: BlindEncodedInput.Route) {
    sealed class Result {
        class Records(val records: List<ByteArray>) : Result()
        object Rejected : Result()
    }

    private val ring = route == BlindEncodedInput.Route.RING_GRID
    private val header = ByteArray(if (ring) BlindProtocol.LPR1_HEADER_BYTES else BlindProtocol.OEM_ENVELOPE_HEADER_BYTES)
    private var headerSize = 0
    private var record: ByteArray? = null
    private var filled = 0
    private var terminalRecord = false
    private var ended = false
    private var failed = false

    fun feed(fragment: ByteArray): Result {
        if (failed || ended && fragment.isNotEmpty()) return reject()
        if (fragment.size > BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD + BlindProtocol.LPR1_HEADER_BYTES) return reject()
        val complete = ArrayList<ByteArray>()
        var at = 0
        while (at < fragment.size) {
            if (ended) return reject()
            if (record == null) {
                val count = minOf(header.size - headerSize, fragment.size - at)
                fragment.copyInto(header, headerSize, at, at + count)
                headerSize += count
                at += count
                if (headerSize != header.size) continue
                val len = if (ring) {
                    val h = BlindProtocol.parseLpr1Header(header) ?: return reject()
                    terminalRecord = h.type == BlindProtocol.LPR1_TYPE_END && h.length == 0
                    if (!terminalRecord && (h.type != BlindProtocol.LPR1_TYPE_FRAME ||
                                h.length !in 1..BlindProtocol.LPR1_MAX_FRAME_BYTES)) return reject()
                    h.length
                } else {
                    val n = BlindProtocol.le32(header, 4)
                    if (BlindProtocol.le32(header, 0) != BlindProtocol.OEM_ENVELOPE_MAGIC ||
                        n !in 1..BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD) return reject()
                    n
                }
                record = ByteArray(header.size + len).also { header.copyInto(it) }
                filled = header.size
            }
            val dst = record!!
            val count = minOf(dst.size - filled, fragment.size - at)
            fragment.copyInto(dst, filled, at, at + count)
            filled += count
            at += count
            if (filled == dst.size) {
                if (complete.size >= 1024) return reject()
                complete.add(dst)
                record = null
                filled = 0
                headerSize = 0
                if (terminalRecord) {
                    ended = true
                    terminalRecord = false
                }
            }
        }
        return Result.Records(complete)
    }

    /** A clean EOF is a stream boundary, not proof a NAL or picture ended cleanly. */
    fun endOfInput(): Boolean {
        if (failed || record != null || headerSize != 0 || ring && !ended) {
            reject()
            return false
        }
        ended = true
        return true
    }

    /** Explicit close/revocation: release partial allocation and prevent further input. */
    fun abort() { reject() }

    private fun reject(): Result {
        failed = true
        record = null
        filled = 0
        headerSize = 0
        return Result.Rejected
    }
}
