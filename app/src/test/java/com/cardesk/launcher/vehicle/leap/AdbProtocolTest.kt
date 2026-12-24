package com.cardesk.launcher.vehicle.leap

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher

/**
 * 第320轮：ADB 鉴权材料的纯 JVM 单测。
 *
 * 覆盖两处「格式错一点就连不上」的关键点（对齐作者 C11CarTool 的 AdbClient）：
 * 1. 公钥 blob 必须是 524 字节 `RSAPublicKey` 结构（Android 9 adbd 才解得出，adb_keys 才持久化）；
 * 2. token 签名必须是 PKCS#1 v1.5 **SHA1 DigestInfo + 原始 RSA 加密**，不是 `SHA1withRSA`。
 */
class AdbProtocolTest {

    private fun keyPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    @Test
    fun publicKeyMaterialIsAndroid9RsaPublicKeyStruct() {
        val kp = keyPair()
        val pub = kp.public as RSAPublicKey
        val raw = AdbProtocol.buildAdbPublicKeyMaterial(pub.modulus, pub.publicExponent)
        assertEquals(524, raw.size)

        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.getInt())            // words = 2048 / 32
        buf.getInt()                               // n0inv
        buf.position(4 + 4 + 64 * 4 + 64 * 4)
        assertEquals(65537, buf.getInt())          // exponent

        val line = AdbProtocol.buildAdbPublicKeyLine(pub.modulus, pub.publicExponent)
        val blob = Base64.getDecoder().decode(line.split(" ")[0])
        assertArrayEquals(raw, blob)
        assertTrue(line.endsWith(" " + AdbProtocol.KEY_COMMENT))
    }

    @Test
    fun signTokenIsPkcs1Sha1DigestInfoPlusRawRsa() {
        val kp = keyPair()
        val token = ByteArray(20) { (it * 7 + 3).toByte() }
        val sig = AdbProtocol.signToken(kp.private, token)
        assertEquals(256, sig.size)

        // 用公钥做原始 RSA 解密，拿回填充块逐段核对
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, kp.public)
        val block = cipher.doFinal(sig)
        assertEquals(256, block.size)
        assertEquals(0x00.toByte(), block[0])
        assertEquals(0x01.toByte(), block[1])

        // 末尾 20 字节必须是原始 token（不是 token 的哈希）
        assertArrayEquals(token, block.copyOfRange(256 - 20, 256))
        // 紧挨 token 前面是 SHA1 DigestInfo ASN.1 头
        val info = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        assertArrayEquals(info, block.copyOfRange(256 - 20 - info.size, 256 - 20))
        // 填充区：00 01 FF…FF 00
        val psEnd = 256 - 20 - info.size - 1
        assertEquals(0x00.toByte(), block[psEnd])
        for (i in 2 until psEnd) assertEquals(0xFF.toByte(), block[i])
    }
}
