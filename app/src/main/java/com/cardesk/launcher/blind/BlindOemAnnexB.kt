package com.cardesk.launcher.blind

/** The original OEM framed stream contains complete Annex-B-prefixed NALs, not naked NALs.
 * A record boundary delimits its last NAL; no cross-record repair, fallback or guessed framing.
 * Keep a conservative subset: ambiguous trailing zero/prefix bytes and malformed EBSP reject. */
internal object BlindOemAnnexB {
    private const val MAX_NALS = 1024
    fun split(payload: ByteArray): List<ByteArray>? {
        if (payload.size !in 5..BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD) return null
        val head = prefix(payload,0)
        if (head == 0) return null
        val nals = ArrayList<ByteArray>()
        var start = head
        var cursor = start
        while (cursor < payload.size) {
            val next = prefix(payload,cursor)
            if (next == 0) { cursor++; continue }
            if (!append(payload,start,cursor,nals)) return null
            start = cursor+next
            cursor = start
        }
        if (!append(payload,start,payload.size,nals)) return null
        return nals
    }
    private fun prefix(bytes: ByteArray, at: Int): Int {
        if (at > bytes.size-3 || bytes[at] != 0.toByte() || bytes[at+1] != 0.toByte()) return 0
        if (at <= bytes.size-4 && bytes[at+2] == 0.toByte() && bytes[at+3] == 1.toByte()) return 4
        return if (bytes[at+2] == 1.toByte()) 3 else 0
    }
    private fun append(bytes: ByteArray,start: Int,end: Int,out: MutableList<ByteArray>): Boolean {
        if (out.size >= MAX_NALS || end-start < 2 || bytes[end-1] == 0.toByte()) return false
        val header = bytes[start].toInt() and 255
        if ((header and 128) != 0 || (header and 31) !in 1..23) return false
        var zeros = 0
        for (i in start+1 until end) {
            val b = bytes[i].toInt() and 255
            if (zeros == 2) {
                if (b <= 2) return false
                if (b == 3) {
                    if (i+1 >= end || (bytes[i+1].toInt() and 255) > 3) return false
                    zeros = 0
                    continue
                }
            }
            zeros = if (b == 0) zeros+1 else 0
        }
        out.add(bytes.copyOfRange(start,end))
        return true
    }
}
