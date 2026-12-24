package com.cardesk.launcher.vehicle.leap

import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * [简体中文] 本机 ADB RSA 密钥对（磁盘持久化，避免每次连接都在车机上弹新指纹）。
 *
 * 移植自 Mariobolo/C11CarTool（MIT）AdbClient.initKeys：私钥 PKCS8、公钥 X509
 * 各写一个文件；两个文件都在才加载，缺一即重新生成。
 *
 * 纯 java.io/java.security 实现、不依赖 Android Context（目录由调用方传入，
 * 生产处为 filesDir/vehicle），因此可直接用临时目录做 JVM 单测。
 */
class AdbKeyStore(private val keyDir: File) {
    /** [简体中文] 磁盘文件名：私钥 adbkey（PKCS8）、公钥 adbkey.pub（X509）。 */
    private val privateKeyFile = File(keyDir, PRIVATE_KEY_NAME)
    private val publicKeyFile = File(keyDir, PUBLIC_KEY_NAME)

    /** [简体中文] 已加载的密钥材料：密钥对 + ADB 公钥行 + 指纹。 */
    data class AdbKeys(
        val keyPair: KeyPair,
        val publicKeyLine: String,
        val fingerprint: String,
    )

    /**
     * [简体中文] 加载已有密钥；不存在或残缺时生成新的 2048 位 RSA 密钥对并落盘。
     * 任何 IO/密钥异常向上抛出，由连接管理器决定是否中止连接
     * （参考实现的策略：密钥不可用绝不连接，避免使用临时密钥反复弹授权框）。
     */
    fun loadOrGenerate(): AdbKeys {
        if (privateKeyFile.exists() && publicKeyFile.exists()) {
            val keyFactory = KeyFactory.getInstance("RSA")
            val privateKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateKeyFile.readBytes()))
            val publicKey = keyFactory.generatePublic(X509EncodedKeySpec(publicKeyFile.readBytes()))
            val line = AdbProtocol.buildAdbPublicKeyLine(
                (publicKey as RSAPublicKey).modulus,
                publicKey.publicExponent,
            )
            return AdbKeys(KeyPair(publicKey, privateKey), line, AdbProtocol.keyFingerprint(line))
        }

        if (!keyDir.exists()) keyDir.mkdirs()
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSA_KEY_BITS)
        val keyPair = generator.generateKeyPair()
        privateKeyFile.writeBytes(keyPair.private.encoded)
        publicKeyFile.writeBytes(keyPair.public.encoded)

        val rsaPublic = keyPair.public as RSAPublicKey
        val line = AdbProtocol.buildAdbPublicKeyLine(rsaPublic.modulus, rsaPublic.publicExponent)
        return AdbKeys(keyPair, line, AdbProtocol.keyFingerprint(line))
    }

    private companion object {
        const val PRIVATE_KEY_NAME = "adbkey"
        const val PUBLIC_KEY_NAME = "adbkey.pub"
        const val RSA_KEY_BITS = 2048
    }
}
