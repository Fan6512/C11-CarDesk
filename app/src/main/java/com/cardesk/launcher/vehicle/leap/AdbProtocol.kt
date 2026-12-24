package com.cardesk.launcher.vehicle.leap

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateKey
import java.util.Base64
import javax.crypto.Cipher

/**
 * [简体中文] ADB 网络协议纯函数层（无 Android、无 Socket 依赖，可直接 JVM 单测）。
 *
 * 移植自 Mariobolo/C11CarTool（MIT，Copyright Mariobolo）的 AdbClient.java，
 * 协议格式参考 https://android.googlesource.com/platform/system/adb/+/master/protocol.txt：
 * 每条消息 = 24 字节小端消息头（command/arg0/arg1/dataLen/dataCheck/magic）+ 载荷。
 * 本对象只做编解码与鉴权材料构造，不持有任何连接状态。
 */
internal object AdbProtocol {
    // [简体中文] ADB 命令字（小端序读写后的整型形态）。
    const val A_CNXN: Int = 0x4e584e43
    const val A_AUTH: Int = 0x48545541
    const val A_OPEN: Int = 0x4e45504f
    const val A_OKAY: Int = 0x59414b4f
    const val A_CLSE: Int = 0x45534c43
    const val A_WRTE: Int = 0x45545257

    const val A_VERSION: Int = 0x01000000
    const val A_MAX_DATA: Int = 4096

    const val AUTH_TYPE_TOKEN: Int = 1
    const val AUTH_TYPE_SIGNATURE: Int = 2
    const val AUTH_TYPE_RSA_PUBLIC: Int = 3

    const val HEADER_SIZE: Int = 24
    const val MAX_PAYLOAD: Int = 1024 * 1024

    /** [简体中文] 公钥行注释；adbd 不校验注释内容，仅用于在 adb_keys 中辨识来源。 */
    const val KEY_COMMENT: String = "sides-blindspot@android"

    /** [简体中文] 一条已解析的 ADB 消息。 */
    data class Message(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray?,
    )

    /** [简体中文] 仅消息头的解析结果（载荷由调用方继续按 dataLen 读取）。 */
    data class Header(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val dataLen: Int,
        val dataCheck: Int,
    )

    /** [简体中文] 载荷字节和校验（无符号字节求和，自然溢出回绕，与 adbd 一致）。 */
    fun checksum(data: ByteArray?): Int {
        if (data == null) return 0
        var sum = 0
        for (b in data) sum += b.toInt() and 0xff
        return sum
    }

    /** [简体中文] 编码一整条 ADB 消息（24 字节头 + 载荷）。 */
    fun encodeMessage(
        command: Int,
        arg0: Int,
        arg1: Int,
        data: ByteArray? = null,
    ): ByteArray {
        val dataLen = data?.size ?: 0
        val buffer = ByteBuffer.allocate(HEADER_SIZE + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(command)
        buffer.putInt(arg0)
        buffer.putInt(arg1)
        buffer.putInt(dataLen)
        buffer.putInt(checksum(data))
        buffer.putInt(command xor 0xffffffff.toInt())
        if (data != null) buffer.put(data)
        return buffer.array()
    }

    /**
     * [简体中文] 解析 24 字节消息头；magic 不符或载荷长度非法（<0 或 >1MB）返回 null。
     * 注意：dataCheck 是否与载荷一致由调用方在读完载荷后自行比对（与参考实现一致，
     * 参考实现读消息时同样只校验 magic 与长度）。
     */
    fun decodeHeader(header: ByteArray): Header? {
        if (header.size < HEADER_SIZE) return null
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLen = buffer.int
        val dataCheck = buffer.int
        val magic = buffer.int
        if (magic != (command xor 0xffffffff.toInt())) return null
        if (dataLen < 0 || dataLen > MAX_PAYLOAD) return null
        return Header(command = command, arg0 = arg0, arg1 = arg1, dataLen = dataLen, dataCheck = dataCheck)
    }

    /**
     * [简体中文] 构造 Android 9 adbd 认的 ADB RSA 公钥二进制材料（**524 字节**）。
     *
     * ```
     * uint32 words        = (bitlen + 31) / 32（2048 位 = 64）
     * uint32 n0inv        = -1 / n[0] mod 2^32
     * uint32 modulus[words]  小端
     * uint32 rr[words]       小端，2^(2*words*32) mod n
     * uint32 exponent        通常 65537
     * ```
     *
     * ## 第320轮：为什么必须改成这个格式
     *
     * 之前这里是旧的「3 字节长度 + 'A' + modulus + exponent」结构（cgutman/AdbLib 风格）。
     * 车机点「始终允许」时，system_server 存进 `/data/misc/adb/adb_keys` 的就是我们发过去
     * 的这段 blob 的 base64；但 Android 9 的 adbd 用 `android_pubkey_decode` 只认上面这种
     * 524 字节 `RSAPublicKey` 结构 —— 旧 blob 解不出来，于是「每次开机点一次始终允许、
     * 下次开机照样弹窗」。车友底座 `C11Privilege` 的 `AdbClient.buildAdbPublicKeyRaw()`
     * 用的正是 524 字节结构，这里逐行对齐（同一把 key 的签名逻辑不变）。
     */
    fun buildAdbPublicKeyMaterial(modulus: BigInteger, exponent: BigInteger): ByteArray {
        val words = (modulus.bitLength() + 31) / 32
        val mask32 = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE)
        val n0 = modulus.and(mask32)
        val n0inv = BigInteger.ONE.shiftLeft(32).subtract(n0.modInverse(BigInteger.ONE.shiftLeft(32))).and(mask32)
        val rr = BigInteger.ONE.shiftLeft(2 * words * 32).mod(modulus)
        val buffer = ByteBuffer.allocate(4 + 4 + 4 * words + 4 * words + 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(words)
        buffer.putInt(n0inv.toInt())
        putLittleEndian(buffer, modulus, words * 4)
        putLittleEndian(buffer, rr, words * 4)
        buffer.putInt(exponent.toInt())
        return buffer.array()
    }

    /** 把 [value] 按 **小端**、固定 [size] 字节写入 [buffer]（不足补 0，超长取低字节）。 */
    private fun putLittleEndian(buffer: ByteBuffer, value: BigInteger, size: Int) {
        val bigEndian = value.toByteArray()
        for (i in 0 until size) {
            val idx = bigEndian.size - 1 - i
            buffer.put(if (idx >= 0) bigEndian[idx] else 0)
        }
    }

    /** [简体中文] 公钥行 = Base64(NO_WRAP，保留填充) + 空格 + comment；不含结尾 NUL。 */
    fun buildAdbPublicKeyLine(modulus: BigInteger, exponent: BigInteger): String {
        val material = buildAdbPublicKeyMaterial(modulus, exponent)
        return Base64.getEncoder().encodeToString(material) + " " + KEY_COMMENT
    }

    /**
     * [简体中文] 公钥指纹，必须与车机弹窗上显示的字符串完全一致。
     *
     * 算法取自 AOSP `UsbDebuggingManager.getFingerprints()`：把公钥行的第一段做 base64 解码，
     * 对**解码后的 blob** 取 MD5，16 字节按大写十六进制、冒号分隔。
     * 之前这里对 "公钥行 + NUL" 取 SHA-256 再截 8 字节，跟弹窗不是同一个东西，
     * 拿来核对只会误导人，也没法用它安全地判断"这个弹窗是不是找我"。
     */
    fun keyFingerprint(publicKeyLine: String): String {
        val blob = Base64.getDecoder().decode(publicKeyLine.trim().split(Regex("\\s+"))[0])
        val digest = MessageDigest.getInstance("MD5").digest(blob)
        val sb = StringBuilder()
        for (i in digest.indices) {
            if (i > 0) sb.append(':')
            sb.append(Character.toUpperCase(Character.forDigit((digest[i].toInt() ushr 4) and 0xf, 16)))
            sb.append(Character.toUpperCase(Character.forDigit(digest[i].toInt() and 0xf, 16)))
        }
        return sb.toString()
    }

    /** SHA1 DigestInfo 的 ASN.1 固定头（与 tananaev/adblib `SIGNATURE_PADDING` 一致）。 */
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    /**
     * [简体中文] 用本机 RSA 私钥对 adbd 的 20 字节鉴权 token 做签名（`AUTH type=2` 载荷）。
     *
     * ## 第320轮：为什么不能再用 `SHA1withRSA`
     *
     * ADB 的签名不是「对 token 做 SHA1 再签摘要」，而是 adbd 把 20 字节随机 token
     * **直接当作 SHA1 摘要**来验：
     * `android_pubkey_verify(token, 20, sig, len)` 按 PKCS#1 v1.5 解开签名后，
     * 比对的就是 `DigestInfo(SHA1) || token`。
     *
     * 用 `Signature.getInstance("SHA1withRSA")` 会先把 token 再 SHA1 一次，
     * 解出来的摘要与 adbd 手里的 token 对不上 → 验签必失败 → 每次都被当成「未授权」，
     * 即使公钥已经在 `adb_keys` 里也连不上，更别说「始终允许」持久化。
     * 作者 `AdbClient.signAdbToken()`（cgutman/AdbLib 同款）用的是下面的原始填充 +
     * `RSA/ECB/NoPadding` 加密，这里逐字节对齐：
     * ```
     * 00 01 FF…FF 00 || 30 21 30 09 06 05 2b 0e 03 02 1a 05 00 04 14 || token(20)
     * ```
     */
    fun signToken(privateKey: PrivateKey, token: ByteArray): ByteArray {
        val keyBytes = (privateKey as? RSAPrivateKey)
            ?.modulus?.bitLength()?.let { (it + 7) / 8 }
            ?.takeIf { it > 0 } ?: 256
        val block = ByteArray(keyBytes)
        block[0] = 0x00
        block[1] = 0x01
        val psLen = keyBytes - 3 - SHA1_DIGEST_INFO.size - token.size
        require(psLen >= 8) { "RSA key too small ($keyBytes bytes)" }
        for (i in 0 until psLen) block[2 + i] = 0xFF.toByte()
        var pos = 2 + psLen
        block[pos++] = 0x00
        System.arraycopy(SHA1_DIGEST_INFO, 0, block, pos, SHA1_DIGEST_INFO.size)
        pos += SHA1_DIGEST_INFO.size
        System.arraycopy(token, 0, block, pos, token.size)

        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(block)
    }
}
