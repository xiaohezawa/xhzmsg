package bck.xahz.app.demo.xhzmsg.data

import android.content.Context
import android.content.SharedPreferences
import bck.xahz.app.demo.xhzmsg.crypto.Hex
import bck.xahz.app.demo.xhzmsg.crypto.Secp256k1
import java.security.SecureRandom

/**
 * 本机身份：密钥对 + 昵称。
 *
 * 需求里「用户名不能忘，并且尽量保证唯一性」就落在这里：
 * 首次启动生成密钥对和一个默认昵称，全部写进 SharedPreferences，之后只读不改；
 * 界面上展示为「昵称 · 公钥后 4 位」，公钥后缀天然全局唯一，重名也分得开。
 */
class IdentityStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("xhzmsg_identity", Context.MODE_PRIVATE)

    val secretKey: ByteArray
        get() {
            ensureInitialized()
            return Hex.decode(prefs.getString(KEY_SECRET, "") ?: "")
        }

    val pubkeyHex: String
        get() {
            ensureInitialized()
            return prefs.getString(KEY_PUBKEY, "") ?: ""
        }

    /** 公钥后缀，用于在昵称后面区分同名用户。 */
    val shortSuffix: String
        get() = pubkeyHex.takeLast(4).ifEmpty { "????" }

    var nickname: String
        get() {
            ensureInitialized()
            return prefs.getString(KEY_NICKNAME, "") ?: ""
        }
        set(value) {
            val trimmed = value.trim().take(24)
            if (trimmed.isEmpty()) return
            prefs.edit().putString(KEY_NICKNAME, trimmed).apply()
        }

    /** 界面与事件里携带的完整展示名。 */
    val uniqueName: String
        get() = "$nickname·$shortSuffix"

    val createdAt: Long
        get() {
            ensureInitialized()
            return prefs.getLong(KEY_CREATED_AT, 0L)
        }

    fun ensureInitialized() {
        if (prefs.contains(KEY_SECRET) && prefs.contains(KEY_PUBKEY)) return
        val secret = Secp256k1.newSecretKey(SecureRandom())
        val pubkey = Hex.encode(Secp256k1.xOnlyPubKey(secret))
        val defaultName = DEFAULT_PREFIX + (1000 + SecureRandom().nextInt(9000))
        prefs.edit()
            .putString(KEY_SECRET, Hex.encode(secret))
            .putString(KEY_PUBKEY, pubkey)
            .putString(KEY_NICKNAME, defaultName)
            .putLong(KEY_CREATED_AT, System.currentTimeMillis())
            .apply()
    }

    /** 重新生成密钥对（等同换一个身份，界面上有明确警告）。 */
    fun regenerateIdentity() {
        val secret = Secp256k1.newSecretKey(SecureRandom())
        val pubkey = Hex.encode(Secp256k1.xOnlyPubKey(secret))
        prefs.edit()
            .putString(KEY_SECRET, Hex.encode(secret))
            .putString(KEY_PUBKEY, pubkey)
            .putLong(KEY_CREATED_AT, System.currentTimeMillis())
            .apply()
    }

    companion object {
        private const val KEY_SECRET = "secret_key_hex"
        private const val KEY_PUBKEY = "pubkey_hex"
        private const val KEY_NICKNAME = "nickname"
        private const val KEY_CREATED_AT = "created_at"
        private const val DEFAULT_PREFIX = "小赫"
    }
}
