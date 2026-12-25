package com.cardesk.launcher.blind

import java.io.ByteArrayOutputStream

/** Bounded subset of ITU-T H.264 7.4.1.2.4: progressive 8-bit 4:2:0 AVC, no FMO/ASO.
 * Unsupported or ambiguous structures fail closed. Only slice headers are parsed, not decoded pixels. */
internal object BlindAvcPicture {
    class Invalid : IllegalArgumentException()
    private fun need(ok: Boolean) { if (!ok) throw Invalid() }
    class Config internal constructor(val width: Int, val height: Int, sps: ByteArray, pps: ByteArray) {
        private val spsBytes = sps.copyOf()
        private val ppsBytes = pps.copyOf()
        fun sps() = byteArrayOf(0,0,0,1) + spsBytes
        fun pps() = byteArrayOf(0,0,0,1) + ppsBytes
        fun same(other: Config) = width == other.width && height == other.height &&
            spsBytes.contentEquals(other.spsBytes) && ppsBytes.contentEquals(other.ppsBytes)
    }
    data class Sps(val id: Int, val frameBits: Int, val poc: Int, val pocBits: Int, val deltaAlwaysZero: Boolean,
        val width: Int, val height: Int, val macroblocks: Int, val raw: ByteArray)
    data class Pps(val id: Int, val spsId: Int, val bottomPoc: Boolean, val raw: ByteArray)
    data class Identity(val frame: Int, val pps: Int, val reference: Boolean, val idr: Boolean,
        val idrId: Int, val pocLsb: Int, val deltaBottom: Int, val delta0: Int, val delta1: Int)
    data class Slice(val firstMb: Int, val identity: Identity, val config: Config)

    /** Observed private SEI payload values only: no trusted clock domain, source identity,
     * frame freshness, capture proof, or resource/permission authority follows from this data. */
    data class UntrustedOemSei(val captureTimestampNs: Long, val monotonicTimestampNs: Long, val sourceSequence: Long)
    sealed class SeiObservation {
        object Absent : SeiObservation()
        object Unknown : SeiObservation()
        data class Observed(val raw: UntrustedOemSei) : SeiObservation()

        fun combine(next: SeiObservation): SeiObservation = when {
            this === Unknown || next === Unknown -> Unknown
            this === Absent -> next
            next === Absent || this == next -> this
            else -> Unknown // conflicting valid values must not overwrite earlier evidence
        }
        fun rawOrNull(): UntrustedOemSei? = (this as? Observed)?.raw
    }

    /** Shared unchanged EBSP-to-RBSP validation for AVC headers and optional SEI observation. */
    private fun rbsp(nal: ByteArray, cap: Int): ByteArray {
        need(nal.size in 2..cap)
        val out = ByteArrayOutputStream()
        var zeros = 0
        for (i in 1 until nal.size) {
            val b = nal[i].toInt() and 255
            if (zeros == 2 && b == 3) {
                need(i + 1 < nal.size && (nal[i+1].toInt() and 255) <= 3)
                zeros = 0
                continue
            }
            need(zeros != 2 || b > 2)
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    // Static protocol observation from the original user-provided APK. Layout is evidence only:
    // H.264 user_data_unregistered (payload type 5), minimum 44 bytes, this exact UUID.
    // The byte at offset 16 and other trailing bytes have no verified meaning.
    private val oemSeiUuid = byteArrayOf(0x02,0x02,0x03,0x04,0x05,0x06,0x07,0x08,
        0x09,0x10,0x11,0x12,0x13,0x14,0x15,0x16)

    fun observeSei(nal: ByteArray): SeiObservation = try {
        need(nal.size >= 2 && nal[0] == 6.toByte())
        val data = rbsp(nal,64*1024) // optional bounded inspection; video bytes stay unchanged
        var at = 0
        var count = 0
        var result: SeiObservation = SeiObservation.Absent
        fun extended(): Int {
            var total = 0
            while (true) {
                need(at < data.size)
                val part = data[at++].toInt() and 255
                total += part // bounded by the 64 KiB input
                if (part != 255) return total
            }
        }
        fun little64(offset: Int): Long {
            var out = 0L
            repeat(8) { i -> out = out or ((data[offset+i].toLong() and 255L) shl (8*i)) }
            return out
        }
        while (at < data.size && !(at == data.lastIndex && data[at] == 0x80.toByte())) {
            need(++count <= 1024)
            val type = extended()
            val size = extended()
            need(size <= data.size - at)
            if (type == 5) {
                need(size >= oemSeiUuid.size)
                if (oemSeiUuid.indices.all { data[at+it] == oemSeiUuid[it] }) {
                    need(size >= 44)
                    val raw = UntrustedOemSei(little64(at+17),little64(at+25),little64(at+33))
                    need(raw.captureTimestampNs >= 0 && raw.monotonicTimestampNs >= 0 && raw.sourceSequence >= 0)
                    result = result.combine(SeiObservation.Observed(raw))
                }
            }
            at += size
        }
        need(at == data.lastIndex && data[at] == 0x80.toByte()) // rbsp_trailing_bits
        result
    } catch (_: IllegalArgumentException) { SeiObservation.Unknown }

    private class Bits(nal: ByteArray, cap: Int) {
        private val data = rbsp(nal,cap)
        private var pos = 0
        fun bits(n: Int): Int {
            need(n in 0..24 && pos <= data.size * 8 - n)
            var value = 0
            repeat(n) { value = (value shl 1) or ((data[pos/8].toInt() ushr (7-pos%8)) and 1); pos++ }
            return value
        }
        fun flag() = bits(1) != 0
        fun ue(max: Int = 65535): Int {
            var zeros = 0
            while (!flag()) { need(++zeros <= 24) }
            val n = (1 shl zeros) - 1 + bits(zeros)
            need(n <= max)
            return n
        }
        fun se(max: Int = 65535): Int {
            val n = ue(max * 2)
            return if (n % 2 == 0) -(n/2) else (n+1)/2
        }
    }
    fun sps(nal: ByteArray): Sps {
        val b = Bits(nal, 4096)
        val profile = b.bits(8)
        need((b.bits(8) and 3) == 0); b.bits(8) // constraints, level
        val id = b.ue(31)
        when (profile) {
            66, 77, 88 -> Unit
            100 -> {
                need(b.ue(3) == 1 && b.ue(6) == 0 && b.ue(6) == 0)
                b.flag()
                // Scaling matrices are an unsupported subset, do not guess bit offsets.
                need(!b.flag())
            }
            else -> throw Invalid()
        }
        val frameBits = b.ue(12) + 4
        val poc = b.ue(2)
        var pocBits = 0
        var deltaAlwaysZero = false
        when (poc) {
            0 -> pocBits = b.ue(12) + 4
            1 -> {
                deltaAlwaysZero = b.flag(); b.se(); b.se()
                repeat(b.ue(255)) { b.se() }
            }
        }
        b.ue(16); b.flag() // references, frame number gaps
        val mbWidth = b.ue(255) + 1
        val mbHeight = b.ue(255) + 1
        need(b.flag()) // frame_mbs_only_flag; no field/interlaced pictures
        b.flag()
        var width = mbWidth * 16
        var height = mbHeight * 16
        if (b.flag()) {
            width -= 2 * (b.ue(2047) + b.ue(2047))
            height -= 2 * (b.ue(2047) + b.ue(2047))
        }
        b.flag() // VUI present: not required for picture identity; native decoder validates full syntax.
        need(width in 16..4096 && height in 16..2160 && width % 2 == 0 && height % 2 == 0 && mbHeight*16 <= 2176)
        return Sps(id, frameBits, poc, pocBits, deltaAlwaysZero, width, height, mbWidth*mbHeight, nal.copyOf())
    }
    fun pps(nal: ByteArray): Pps {
        val b = Bits(nal, 4096)
        val id = b.ue(255); val spsId = b.ue(31)
        b.flag(); val bottom = b.flag()
        need(b.ue(7) == 0) // no slice groups
        b.ue(31); b.ue(31); b.flag(); b.bits(2); b.se(51); b.se(51); b.se(51)
        b.flag(); b.flag(); need(!b.flag()) // no redundant pictures
        return Pps(id, spsId, bottom, nal.copyOf())
    }
    fun slice(nal: ByteArray, sps: Map<Int,Sps>, pps: Map<Int,Pps>): Slice {
        val b = Bits(nal, BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD)
        val first = b.ue(65535)
        val type = b.ue(9) % 5
        need(type in 0..2) // P/B/I, no SP/SI
        val p = pps[b.ue(255)] ?: throw Invalid()
        val s = sps[p.spsId] ?: throw Invalid()
        need(first < s.macroblocks)
        val frame = b.bits(s.frameBits)
        val idr = (nal[0].toInt() and 31) == 5
        val reference = (nal[0].toInt() and 0x60) != 0
        need(!idr || reference && type == 2 && frame == 0)
        val idrId = if (idr) b.ue() else -1
        var pocLsb = -1; var deltaBottom = 0; var delta0 = 0; var delta1 = 0
        if (s.poc == 0) {
            pocLsb = b.bits(s.pocBits)
            if (p.bottomPoc) deltaBottom = b.se()
        } else if (s.poc == 1 && !s.deltaAlwaysZero) {
            delta0 = b.se()
            if (p.bottomPoc) delta1 = b.se()
        }
        return Slice(first, Identity(frame, p.id, reference, idr, idrId, pocLsb, deltaBottom, delta0, delta1),
            Config(s.width,s.height,s.raw,p.raw))
    }
}

/** An AUD or the next *different* primary picture is a boundary, never a transport record or slice count. */
internal class BlindAvcPictureAssembler(private val input: BlindEncodedInput, private val ticket: BlindEncodedInput.Ticket) {
    class AccessUnit internal constructor(val ticket: BlindEncodedInput.Ticket, bytes: ByteArray,
        val sampledAtMs: Long, val idr: Boolean, val config: BlindAvcPicture.Config, val sequence: Long,
        val untrustedOemSei: BlindAvcPicture.UntrustedOemSei?) {
        private val data = bytes.copyOf()
        val annexB: ByteArray get() = data.copyOf()
    }
    sealed class Result {
        object Waiting : Result()
        class Unit(val unit: AccessUnit) : Result()
        object Rejected : Result()
    }
    private val sps = mutableMapOf<Int, BlindAvcPicture.Sps>()
    private val pps = mutableMapOf<Int, BlindAvcPicture.Pps>()
    private val limit = BlindProtocol.OEM_ENVELOPE_MAX_PAYLOAD
    private var pending = ByteArrayOutputStream()
    private var oldest = -1L
    private var lastNumber = -1L
    private var lastAt = -1L
    private var picture: BlindAvcPicture.Slice? = null
    private var activeConfig: BlindAvcPicture.Config? = null
    private var sequence = 0L
    private var closed = false
    private var aud = false
    private var prefixCount = 0
    private var sei: BlindAvcPicture.SeiObservation = BlindAvcPicture.SeiObservation.Absent

    fun offer(nal: BlindAvcNalStream.Nal, now: Long, evidence: BlindEncodedInput.Evidence): Result = try {
        checked(nal, now, evidence)
    } catch (_: IllegalArgumentException) { reject() }

    private fun checked(nal: BlindAvcNalStream.Nal, now: Long, evidence: BlindEncodedInput.Evidence): Result {
        if (closed || nal.ticket !== ticket || nal.bytes.size !in 1..limit || nal.number != lastNumber+1 ||
            nal.sampledAtMs < lastAt || !input.sampleCurrent(ticket,nal.sampledAtMs,now,evidence) ||
            oldest >= 0 && !input.sampleCurrent(ticket,oldest,now,evidence)) return reject()
        lastNumber = nal.number; lastAt = nal.sampledAtMs
        var output: AccessUnit? = null
        when (nal.type) {
            9 -> {
                if (nal.bytes.size != 2 || (nal.bytes[1].toInt() and 0x1f) != 0x10 || aud && picture == null) return reject()
                if (picture != null) output = finish() else if (prefixCount != 0) return reject()
                aud = true
            }
            6, 7, 8 -> {
                if (picture != null) output = finish()
                when (nal.type) {
                    7 -> {
                        val value = BlindAvcPicture.sps(nal.bytes)
                        if (activeConfig != null && sps[value.id]?.raw?.contentEquals(value.raw) != true) return reject()
                        sps[value.id] = value
                    }
                    8 -> {
                        val value = BlindAvcPicture.pps(nal.bytes)
                        if (!sps.containsKey(value.spsId) || activeConfig != null && pps[value.id]?.raw?.contentEquals(value.raw) != true) return reject()
                        pps[value.id] = value
                    }
                    6 -> sei = sei.combine(BlindAvcPicture.observeSei(nal.bytes))
                    else -> Unit
                }
            }
            1, 5 -> {
                val slice = BlindAvcPicture.slice(nal.bytes,sps,pps)
                val old = picture
                if (old != null && slice.identity != old.identity) {
                    if (slice.firstMb != 0) return reject()
                    output = finish()
                } else if (old != null && (slice.firstMb <= old.firstMb || !slice.config.same(old.config))) return reject()
                if (picture == null && slice.firstMb != 0) return reject()
                if (activeConfig?.same(slice.config) == false) return reject()
                picture = slice
            }
            12 -> if (picture == null) return reject()
            else -> return reject() // partition/extension/EOS: never infer or flush a final picture
        }
        if (++prefixCount > 1024 || pending.size() > limit-4-nal.bytes.size) return reject()
        if (oldest < 0) oldest = nal.sampledAtMs
        pending.write(nal.annexB())
        return output?.let { Result.Unit(it) } ?: Result.Waiting
    }

    private fun finish(): AccessUnit? {
        val p = picture ?: throw BlindAvcPicture.Invalid()
        val result = if (activeConfig != null || p.identity.idr) {
            if (activeConfig?.same(p.config) == false || sequence == Long.MAX_VALUE) throw BlindAvcPicture.Invalid()
            activeConfig = p.config
            AccessUnit(ticket,pending.toByteArray(),oldest,p.identity.idr,p.config,sequence++,sei.rawOrNull())
        } else null
        pending.reset(); oldest = -1; picture = null; aud = false; prefixCount = 0
        sei = BlindAvcPicture.SeiObservation.Absent
        return result
    }

    fun close() {
        closed = true; pending = ByteArrayOutputStream(); sps.clear(); pps.clear(); picture = null; activeConfig = null
        sei = BlindAvcPicture.SeiObservation.Absent
        input.close(ticket)
    }
    private fun reject(): Result { close(); return Result.Rejected }
}
