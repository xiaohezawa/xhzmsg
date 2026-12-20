package bck.xahz.app.demo.xhzmsg.crypto

/**
 * 自己的 Base64（标准字母表、无换行）。
 * 不用 android.util.Base64 是为了让加解密逻辑能在普通 JVM 单元测试里跑到；
 * 也不用 java.util.Base64，因为它要 API 26，而本项目 minSdk 是 24。
 */
object Base64Codec {

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val REVERSE = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, c -> table[c.code] = index }
    }

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else -1
            sb.append(ALPHABET[b0 ushr 2])
            sb.append(ALPHABET[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 ushr 4 else 0)])
            if (b1 >= 0) sb.append(ALPHABET[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 ushr 6 else 0)]) else sb.append('=')
            if (b2 >= 0) sb.append(ALPHABET[b2 and 0x3F]) else sb.append('=')
            i += 3
        }
        return sb.toString()
    }

    fun decode(text: String): ByteArray {
        val clean = text.filterNot { it == '\n' || it == '\r' || it == ' ' }
        require(clean.length % 4 == 0) { "invalid base64 length" }
        val out = java.io.ByteArrayOutputStream(clean.length * 3 / 4)
        var i = 0
        while (i < clean.length) {
            val c0 = clean[i]
            val c1 = clean[i + 1]
            val c2 = clean[i + 2]
            val c3 = clean[i + 3]
            val v0 = value(c0)
            val v1 = value(c1)
            val v2 = if (c2 == '=') 0 else value(c2)
            val v3 = if (c3 == '=') 0 else value(c3)
            out.write((v0 shl 2) or (v1 ushr 4))
            if (c2 != '=') out.write(((v1 and 0x0F) shl 4) or (v2 ushr 2))
            if (c3 != '=') out.write(((v2 and 0x03) shl 6) or v3)
            i += 4
        }
        return out.toByteArray()
    }

    private fun value(c: Char): Int {
        val v = if (c.code < 128) REVERSE[c.code] else -1
        require(v >= 0) { "invalid base64 char: $c" }
        return v
    }
}
