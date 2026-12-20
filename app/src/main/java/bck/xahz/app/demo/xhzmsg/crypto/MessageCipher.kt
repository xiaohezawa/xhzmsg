package bck.xahz.app.demo.xhzmsg.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 消息正文的可逆加密。
 *
 * 密钥就是字符串 "xhzmsg_relay"（按需求固定），用 SHA-256 派生成 256 位 AES 密钥，
 * 每条消息一个随机 12 字节 IV，AES/GCM/NoPadding，输出 "xhz1:" + Base64(iv || 密文)。
 *
 * 必须说清楚：这是「约定密钥」而不是真正的保密 —— 任何拿到客户端源码的人都能解开。
 * 它挡住的是 relay 的随手索引和搜索引擎，不是有心的读者。真正的私密通信要靠 NIP-44 那类方案。
 */
object MessageCipher {

    private const val PREFIX = "xhz1:"
    private const val KEY_PASSPHRASE = "xhzmsg_relay"
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12

    private val key: ByteArray by lazy {
        MessageDigest.getInstance("SHA-256").digest(KEY_PASSPHRASE.toByteArray(Charsets.UTF_8))
    }

    fun encrypt(plain: String): String {
        val iv = ByteArray(IV_BYTES)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64Codec.encode(iv + encrypted)
    }

    /** 解析失败（包括不是本客户端发的明文事件）返回 null。 */
    fun decrypt(payload: String): String? {
        if (!payload.startsWith(PREFIX)) return null
        return try {
            val raw = Base64Codec.decode(payload.substring(PREFIX.length))
            if (raw.size <= IV_BYTES) return null
            val iv = raw.copyOfRange(0, IV_BYTES)
            val body = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            String(cipher.doFinal(body), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
