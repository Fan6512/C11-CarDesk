package com.cardesk.launcher.blind

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * 环影补盲链路的**纯协议解析层**（无 Android 依赖，直接跑 JVM 单测）。
 *
 * 这里的帧格式全部来自对《乐盯补盲助手 0.84-MOD92》的协议解析（详见 `docs/06`）：
 *
 * 1. **LPR1**：C11 环影只读缓冲 helper 通过 ADB 二进制流输出的帧格式
 *    （9 字节头 `"LPR1" + type(u8) + len(BE32)`；`type=1` 数据、`2` 结束、`3` 自检失败）。
 * 2. **OEM 封装帧**：原厂推流（`lp_cams_push`）每条 TCP 连接上的帧格式
 *    （`MAGIC=1234567890` 小端 32 位 + `len` 小端 32 位 + `payload`，payload 为单个 NAL）。
 * 3. **`/mnt/mmap` 环影头**：`around_head.txt` 20 字节头（大端序号 + 状态字节 + 大端槽位号）
 *    与槽数据文件（大端 4 字节长度 + 负载）。
 * 4. **Annex-B 拆分**：把连续 H.264 字节流按 `00 00 01` / `00 00 00 01` 拆成 NAL 单元。
 *
 * 本层只做格式校验与拆包，不持有任何状态机；上层（取流/解码）负责重连与超时。
 */
object BlindProtocol {

    // ------------------------------------------------------------ LPR1（C11 环影只读缓冲）

    /** LPR1 固定头长度：4 字节魔数 + 1 字节类型 + 4 字节大端长度。 */
    const val LPR1_HEADER_BYTES = 9

    /** 数据帧。 */
    const val LPR1_TYPE_FRAME = 1

    /** 正常结束标记（长度必须为 0）。 */
    const val LPR1_TYPE_END = 2

    /** helper 自检失败标记（长度必须为 0）。 */
    const val LPR1_TYPE_INVALID = 3

    /** 单帧负载上限（与环影槽位上限一致）。 */
    const val LPR1_MAX_FRAME_BYTES = 1_228_796

    /** 解析出的 LPR1 头（尚未读取负载）。 */
    data class Lpr1Header(val type: Int, val length: Int)

    /** 读取到的一帧 LPR1 结果。 */
    sealed class Lpr1Frame {
        /** `type=1` 的数据帧，[payload] 是 H.264 Annex-B 字节片段。 */
        class Data(val payload: ByteArray) : Lpr1Frame()

        /** `type=2, len=0`：helper 正常收尾。读到它之后不应再有数据。 */
        object End : Lpr1Frame()

        /** 协议违规或 helper 自检失败；[reason] 只进日志。 */
        data class Invalid(val reason: String) : Lpr1Frame()
    }

    /**
     * 解析 9 字节 LPR1 头。魔数不符或长度不足返回 `null`。
     *
     * 长度按**无符号**大端 32 位解释；负值（最高位为 1）等价于超大长度，交给调用方按类型判非法。
     */
    fun parseLpr1Header(header: ByteArray, offset: Int = 0): Lpr1Header? {
        if (offset < 0 || offset > header.size || header.size - offset < LPR1_HEADER_BYTES) return null
        if (header[offset] != 'L'.code.toByte() ||
            header[offset + 1] != 'P'.code.toByte() ||
            header[offset + 2] != 'R'.code.toByte() ||
            header[offset + 3] != '1'.code.toByte()
        ) return null
        val type = header[offset + 4].toInt() and 0xFF
        val len = be32(header, offset + 5).toLong() and 0xFFFF_FFFFL
        if (len > Int.MAX_VALUE.toLong()) return Lpr1Header(type, Int.MAX_VALUE)
        return Lpr1Header(type, len.toInt())
    }

    /**
     * 从 [input] 读下一帧 LPR1。
     *
     * 返回：
     * - `null`：在帧边界遇到流结束（干净 EOF）；
     * - [Lpr1Frame.Data] / [Lpr1Frame.End] / [Lpr1Frame.Invalid]。
     *
     * 语义与对方解析器一致：
     * - 头魔数不符 / 长度不足 → `Invalid`；
     * - `type=2 && len=0` → `End`；
     * - `type=3 && len=0` → `Invalid`（helper 报告状态不一致）；
     * - 仅 `type=1 && len ∈ (0, LPR1_MAX_FRAME_BYTES]` 视为数据帧；
     * - 其余组合一律 `Invalid`。
     */
    @Throws(IOException::class)
    fun readLpr1(input: InputStream): Lpr1Frame? {
        val header = ByteArray(LPR1_HEADER_BYTES)
        if (!readFully(input, header, allowCleanEof = true)) return null
        val parsed = parseLpr1Header(header)
            ?: return Lpr1Frame.Invalid("bad LPR1 magic")
        when {
            parsed.type == LPR1_TYPE_END && parsed.length == 0 -> return Lpr1Frame.End
            parsed.type == LPR1_TYPE_INVALID && parsed.length == 0 ->
                return Lpr1Frame.Invalid("ring helper reported invalid state")
            parsed.type == LPR1_TYPE_FRAME && parsed.length in 1..LPR1_MAX_FRAME_BYTES -> {
                val payload = ByteArray(parsed.length)
                if (!readFully(input, payload, allowCleanEof = false)) {
                    throw EOFException("LPR1 payload truncated: want ${parsed.length}")
                }
                return Lpr1Frame.Data(payload)
            }
            else -> return Lpr1Frame.Invalid("invalid LPR1 type=${parsed.type} len=${parsed.length}")
        }
    }

    // ------------------------------------------------------------ OEM 封装帧（原厂推流）

    /** 原厂推流帧头魔数（小端 32 位 `0x499602D2`）。 */
    const val OEM_ENVELOPE_MAGIC = 1_234_567_890

    /** 原厂推流帧头长度：魔数 4 字节 + 长度 4 字节。 */
    const val OEM_ENVELOPE_HEADER_BYTES = 8

    /** 单帧负载上限（8 MiB）。 */
    const val OEM_ENVELOPE_MAX_PAYLOAD = 8 * 1024 * 1024

    /**
     * 从原厂推流连接读一帧：`[MAGIC LE32][len LE32][payload]`。
     *
     * @return `null` 表示在帧边界干净 EOF；魔数不符或长度非法抛 [IOException]（调用方应重连）。
     */
    @Throws(IOException::class)
    fun readOemEnvelope(input: InputStream): ByteArray? {
        val header = ByteArray(OEM_ENVELOPE_HEADER_BYTES)
        if (!readFully(input, header, allowCleanEof = true)) return null
        val magic = le32(header, 0)
        val len = le32(header, 4)
        if (magic != OEM_ENVELOPE_MAGIC) {
            throw IOException("bad OEM frame magic: 0x${Integer.toHexString(magic)}")
        }
        if (len <= 0 || len > OEM_ENVELOPE_MAX_PAYLOAD) {
            throw IOException("invalid OEM payload length: $len")
        }
        val payload = ByteArray(len)
        if (!readFully(input, payload, allowCleanEof = false)) {
            throw EOFException("OEM payload truncated: want $len")
        }
        return payload
    }

    // ------------------------------------------------------------ /mnt/mmap 环影缓冲

    /** 环影头文件固定长度（`around_head.txt`）。 */
    const val RING_HEAD_BYTES = 20

    /** 环影槽位数量（`around`）。`front` 模式为 10。 */
    const val RING_SLOTS_AROUND = 5

    /** 前视槽位数量（`front`）。 */
    const val RING_SLOTS_FRONT = 10

    /** 槽数据文件头：大端 4 字节长度。 */
    const val RING_SLOT_LENGTH_BYTES = 4

    /** 单个槽位负载上限。 */
    const val RING_MAX_SLOT_BYTES = 1_228_796

    /**
     * 环影头解析结果。
     *
     * @param sequence 头文件 `[0..3]` 大端无符号序号（单调递增，回绕靠差值判断）
     * @param flag `[4]` 状态字节；`0` 表示有效
     * @param slot `[5..8]` 大端当前槽位号（`around` 合法范围 `0 until RING_SLOTS_AROUND`）
     */
    data class RingHead(val sequence: Long, val flag: Int, val slot: Int) {
        /** Current C11 around-ring candidate only; no front-ring adapter in this module. */
        val valid: Boolean get() = flag == 0 && slot in 0 until RING_SLOTS_AROUND
    }

    /** 解析 20 字节环影头；长度不足返回 `null`。`[9..19]` 未被 helper 读取，不解析。 */
    fun parseRingHead(bytes: ByteArray): RingHead? {
        if (bytes.size < RING_HEAD_BYTES) return null
        return RingHead(
            sequence = be32(bytes, 0).toLong() and 0xFFFF_FFFFL,
            flag = bytes[4].toInt() and 0xFF,
            slot = be32(bytes, 5),
        )
    }

    /**
     * 解析槽数据文件：`[len BE32][payload]`。
     *
     * 长度必须 `∈ (0, RING_MAX_SLOT_BYTES]` 且不超过实际可用字节数；否则返回 `null`。
     */
    fun parseRingSlot(bytes: ByteArray): ByteArray? {
        if (bytes.size < RING_SLOT_LENGTH_BYTES) return null
        val len = be32(bytes, 0)
        if (len <= 0 || len > RING_MAX_SLOT_BYTES) return null
        if (bytes.size < RING_SLOT_LENGTH_BYTES + len) return null
        return bytes.copyOfRange(RING_SLOT_LENGTH_BYTES, RING_SLOT_LENGTH_BYTES + len)
    }

    // ------------------------------------------------------------ Annex-B

    /**
     * 把连续 H.264 Annex-B 字节流拆成 NAL 单元（不含起始码）。
     *
     * 规则：
     * - 起始码 `00 00 01` 或 `00 00 00 01` 均可；
     * - 起始码之前的垃圾字节丢弃（与常见解码器容错一致）；
     * - 空 NAL（两个起始码相邻）跳过；
     * - 最后一个 NAL 一直取到缓冲区结尾（本函数面向完整缓冲；跨包拼接由上层负责）。
     */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        var nalStart = -1
        var i = 0
        while (i + 2 < data.size) {
            val scLen = when {
                data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 -> 3
                i + 3 < data.size && data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                    data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1 -> 4
                else -> 0
            }
            if (scLen == 0) {
                i++
                continue
            }
            if (nalStart >= 0 && i > nalStart) {
                result.add(data.copyOfRange(nalStart, i))
            }
            i += scLen
            nalStart = i
        }
        if (nalStart >= 0 && nalStart < data.size) {
            result.add(data.copyOfRange(nalStart, data.size))
        }
        return result
    }

    // ------------------------------------------------------------ 工具

    /** 大端有符号 32 位（与 `AroundRingStream.be32` 一致；无符号场景由调用方 `and 0xFFFFFFFFL`）。 */
    internal fun be32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    /** 小端 32 位（与 `OemEncodedFrames.littleEndianInt` 一致）。 */
    internal fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    /**
     * 读满 [dst]。`allowCleanEof=true` 时，若一个字节都没读到就返回 `false`（干净 EOF）；
     * 读到一半断了则抛 [EOFException]。
     */
    @Throws(IOException::class)
    private fun readFully(input: InputStream, dst: ByteArray, allowCleanEof: Boolean): Boolean {
        var off = 0
        while (off < dst.size) {
            val n = input.read(dst, off, dst.size - off)
            if (n < 0) {
                if (off == 0 && allowCleanEof) return false
                throw EOFException("unexpected EOF after $off/${dst.size} bytes")
            }
            if (n == 0) throw IOException("input made no progress")
            off += n
        }
        return true
    }
}
