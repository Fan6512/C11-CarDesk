package com.cardesk.launcher.vehicle.leap

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * UDS 诊断通道（只读）—— 直接问 BMS 要电量。
 *
 * ## 为什么加这条路（2.0.33）
 *
 * 用户实车反馈：状态栏与续航卡的电量百分比、续航一直是 `--`。
 * 这两项在车机上都是**只在变化时推一次**的 logcat 事件，车停着就可能长时间不出现；
 * 而车友的 `C11CarTool` 在 v0.3.30/v0.3.34 里补了一条**不依赖 logcat、也不需要 ADB**
 * 的通道：车机内部有一个诊断网关，用纯 TCP 就能发 UDS `0x22`（读数据）去问 BMS。
 *
 * 协议与 ECU/DID 全部照抄 `Mariobolo/C11CarTool` 的 `vehicle/UdsClient.java`
 * （他那边标注「实测逆向」）：
 *
 * ```
 *   网关 192.168.1.1:30086，BMS 诊断地址 0x722
 *   请求 24 字节：01 FE 01 80 10 00 00 00 | le32(canId) | 08 | PCI | UDS 数据 | BB 填充
 *   响应 8 字节头：[4..7] = le32(payload 长度)；payload: le32(canId) | 长度 | CAN 数据
 * ```
 *
 * ## 三条硬约束（照抄，别"优化"）
 *
 * 1. **一次请求一条连接** —— 同一连接连发会响应错位；
 * 2. **两次请求间隔 ≥ 500 ms** —— 网关是共享资源，其他系统服务也在用；
 * 3. **只发只读服务** —— 只允许 `0x22`（读 DID）、`0x10`（会话）、`0x3E`（保活），
 *    写类服务在这里**直接拒绝**，避免误改车辆状态或清故障码。
 *
 * ## 现状
 *
 * 只读三个 DID：SOC(`0x01F0`)、总压(`0x01A0`)、总电流(`0x01B2`)。
 * 拿到 SOC 就当 logcat 那条路的**兜底**：logcat 已经有值时不覆盖（两边口径差 0.1%，
 * 来回覆盖会让数字抖）。
 */
object UdsBms {

    /** 诊断网关（车机内部网络，非外网）。 */
    private const val HOST = "192.168.1.1"
    private const val PORT = 30086

    /** BMS（电池管理）ECU 的诊断 CAN ID。 */
    const val ECU_BMS = 0x722

    private const val CONNECT_TIMEOUT_MS = 1_200
    private const val READ_TIMEOUT_MS = 700
    private const val MIN_INTERVAL_MS = 500L

    /** DID：电量（2 字节，0.1%）。 */
    private const val DID_SOC = 0x01F0

    /** DID：电池总压（4 字节，0.001V）。 */
    private const val DID_PACK_V = 0x01A0

    /** DID：电池电流（4 字节，0.01A，有符号，正=放电）。 */
    private const val DID_PACK_A = 0x01B2

    @Volatile
    private var lastRequestAt = 0L

    /** 最近一次失败原因（诊断页显示用）。 */
    @Volatile
    var lastError: String = ""
        private set

    /** 网关是否可达（发一次 TesterPresent）。 */
    fun probe(): Boolean {
        val r = request(ECU_BMS, byteArrayOf(0x3E, 0x00)) ?: return false
        return r.size >= 2 && (r[0].toInt() and 0xFF) == 0x7E
    }

    /** 电量（%），读不到返回 null。 */
    fun soc(): Float? {
        val d = readDid(DID_SOC) ?: return null
        if (d.size < 2) return null
        val v = be(d, 2) / 10f
        return v.takeIf { it in 0f..100f }
    }

    /** 电池总压（V）。 */
    fun packVoltage(): Float? {
        val d = readDid(DID_PACK_V) ?: return null
        if (d.size < 4) return null
        return (be(d, 4) / 1000f).takeIf { it in 100f..500f }
    }

    /** 电池总电流（A，正=放电）。 */
    fun packCurrent(): Float? {
        val d = readDid(DID_PACK_A) ?: return null
        if (d.size < 4) return null
        val raw = be(d, 4).toInt()
        return (raw / 100f).takeIf { it in -400f..400f }
    }

    /** 读一个 DID，返回去掉 `0x62` 回显头的数据；失败返回 null。 */
    private fun readDid(did: Int): ByteArray? {
        val r = request(ECU_BMS, byteArrayOf(0x22, ((did shr 8) and 0xFF).toByte(), (did and 0xFF).toByte()))
            ?: return null
        if (r.size < 3) return null
        if ((r[0].toInt() and 0xFF) != 0x62) return null
        val echo = ((r[1].toInt() and 0xFF) shl 8) or (r[2].toInt() and 0xFF)
        if (echo != did) return null
        val n = r.size - 3
        if (n <= 0) return null
        return r.copyOfRange(3, r.size)
    }

    /**
     * 发一次 UDS 请求（独立连接、带节流）。
     *
     * @param ecu 目标 ECU 的 CAN ID
     * @param uds UDS 数据（≤ 7 字节）；首字节不是只读服务时直接拒绝
     * @return 响应里剥离 PCI 的 UDS 数据；失败返回 null
     */
    private fun request(ecu: Int, uds: ByteArray): ByteArray? {
        if (uds.isEmpty() || uds.size > 7) return null
        if (!isReadOnlyService(uds[0].toInt() and 0xFF)) {
            lastError = "拒绝非只读服务 0x" + Integer.toHexString(uds[0].toInt() and 0xFF)
            return null
        }
        // 节流：网关共享，两次请求之间必须留够 500 ms
        val now = System.currentTimeMillis()
        val wait = MIN_INTERVAL_MS - (now - lastRequestAt)
        if (wait > 0) runCatching { Thread.sleep(wait) }
        lastRequestAt = System.currentTimeMillis()

        var sock: Socket? = null
        return try {
            sock = Socket()
            sock.connect(InetSocketAddress(HOST, PORT), CONNECT_TIMEOUT_MS)
            sock.soTimeout = READ_TIMEOUT_MS
            val input: InputStream = sock.getInputStream()
            val output: OutputStream = sock.getOutputStream()

            // 8 字节 CAN 帧：PCI + UDS 数据 + 0xBB 填充
            val can8 = ByteArray(8) { 0xBB.toByte() }
            can8[0] = uds.size.toByte()
            System.arraycopy(uds, 0, can8, 1, uds.size)

            output.write(wire24(ecu, can8))
            output.flush()

            val hdr = ByteArray(8)
            var got = 0
            val deadline = System.currentTimeMillis() + READ_TIMEOUT_MS
            while (got < 8 && System.currentTimeMillis() < deadline) {
                val n = input.read(hdr, got, 8 - got)
                if (n < 0) return null
                got += n
            }
            if (got < 8) {
                lastError = "响应头不足 8 字节"
                return null
            }

            val plen = (hdr[4].toInt() and 0xFF) or
                ((hdr[5].toInt() and 0xFF) shl 8) or
                ((hdr[6].toInt() and 0xFF) shl 16) or
                ((hdr[7].toInt() and 0xFF) shl 24)
            if (plen <= 0 || plen > 4096) {
                lastError = "payload 长度异常 $plen"
                return null
            }

            val p = ByteArray(plen)
            got = 0
            val deadline2 = System.currentTimeMillis() + READ_TIMEOUT_MS
            while (got < plen && System.currentTimeMillis() < deadline2) {
                val n = input.read(p, got, plen - got)
                if (n < 0) return null
                got += n
            }
            if (got < plen) {
                lastError = "payload 读不满 $got/$plen"
                return null
            }

            val dlen = minOf(p[4].toInt() and 0xFF, 8)
            if (dlen < 2) return null
            val pci = p[5].toInt() and 0xFF
            if (((pci shr 4) and 0xF) != 0) return null // 只支持单帧响应
            val len = pci and 0xF
            if (len < 1 || dlen < len + 1) return null
            val resp = p.copyOfRange(6, 6 + len)
            if ((resp[0].toInt() and 0xFF) == 0x7F) { // 否定响应
                lastError = "BMS 否定响应"
                return null
            }
            lastError = ""
            resp
        } catch (t: Throwable) {
            // 连不上就只记一次原因：别每秒往落盘日志里刷同一句
            if (lastError != (t.message ?: "")) {
                lastError = t.message ?: t.javaClass.simpleName
                Logx.w(LogTags.VEHICLE, "UDS 通道不可用", "err" to lastError)
            }
            null
        } finally {
            runCatching { sock?.close() }
        }
    }

    /** 24 字节 wire 帧（协议头 + CAN ID + 8 字节数据）。 */
    private fun wire24(canId: Int, can8: ByteArray): ByteArray {
        val b = ByteArray(24)
        b[0] = 0x01
        b[1] = 0xFE.toByte()
        b[2] = 0x01
        b[3] = 0x80.toByte()
        b[4] = 0x10
        b[8] = canId.toByte()
        b[9] = (canId shr 8).toByte()
        b[10] = (canId shr 16).toByte()
        b[11] = (canId shr 24).toByte()
        b[12] = 8
        System.arraycopy(can8, 0, b, 13, 8)
        return b
    }

    /** 无符号大端整数（取前 n 字节）。 */
    private fun be(d: ByteArray, n: Int): Long {
        var v = 0L
        for (i in 0 until minOf(n, d.size)) {
            v = (v shl 8) or (d[i].toLong() and 0xFF)
        }
        return v
    }

    /** 只读服务白名单：读数据 / 切会话 / 保活。 */
    private fun isReadOnlyService(sid: Int): Boolean =
        sid == 0x22 || sid == 0x10 || sid == 0x3E
}
