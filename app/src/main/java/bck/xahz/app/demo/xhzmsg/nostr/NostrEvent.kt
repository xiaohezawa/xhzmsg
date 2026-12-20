package bck.xahz.app.demo.xhzmsg.nostr

import bck.xahz.app.demo.xhzmsg.crypto.Hex
import bck.xahz.app.demo.xhzmsg.crypto.Secp256k1
import org.json.JSONArray
import org.json.JSONObject

/**
 * NIP-01 事件。
 *
 * 事件的 id 是「[0,pubkey,created_at,kind,tags,content]」这段规范 JSON 的 SHA-256。
 * 注意：这里自己手写序列化，不用 org.json 的 toString —— Android 版 org.json 会把 "/" 转义成 "\/"，
 * 那样算出来的 id 会和别的客户端不一致，签名就对不上了。
 */
data class NostrEvent(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String
) {

    /** 规范序列化，用于计算 id。 */
    fun serializeForId(): String = buildString {
        append("[0,")
        append(NostrJson.quote(pubkey))
        append(',')
        append(createdAt)
        append(',')
        append(kind)
        append(',')
        append(NostrJson.tags(tags))
        append(',')
        append(NostrJson.quote(content))
        append(']')
    }

    /** 发到 relay 的完整 JSON。 */
    fun toJson(): String = buildString {
        append('{')
        append("\"id\":").append(NostrJson.quote(id)).append(',')
        append("\"pubkey\":").append(NostrJson.quote(pubkey)).append(',')
        append("\"created_at\":").append(createdAt).append(',')
        append("\"kind\":").append(kind).append(',')
        append("\"tags\":").append(NostrJson.tags(tags)).append(',')
        append("\"content\":").append(NostrJson.quote(content)).append(',')
        append("\"sig\":").append(NostrJson.quote(sig))
        append('}')
    }

    fun tagValue(name: String): String? =
        tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)

    fun verify(): Boolean {
        if (id.length != 64 || pubkey.length != 64 || sig.length != 128) return false
        val expectedId = Hex.encode(Secp256k1.sha256(serializeForId().toByteArray(Charsets.UTF_8)))
        if (expectedId != id) return false
        return runCatching {
            Secp256k1.verify(
                Hex.decode(id),
                Hex.decode(pubkey),
                Hex.decode(sig)
            )
        }.getOrDefault(false)
    }

    companion object {
        const val KIND_TEXT_NOTE = 1
        const val KIND_AUTH = 22242

        fun computeId(
            pubkey: String,
            createdAt: Long,
            kind: Int,
            tags: List<List<String>>,
            content: String
        ): String {
            val prose = NostrEvent(
                id = "",
                pubkey = pubkey,
                createdAt = createdAt,
                kind = kind,
                tags = tags,
                content = content,
                sig = ""
            )
            return Hex.encode(Secp256k1.sha256(prose.serializeForId().toByteArray(Charsets.UTF_8)))
        }

        /** 构造并签名一个事件。 */
        fun create(
            secretKey: ByteArray,
            kind: Int,
            tags: List<List<String>>,
            content: String,
            createdAt: Long = System.currentTimeMillis() / 1000,
            aux: ByteArray = ByteArray(32)
        ): NostrEvent {
            val pubkey = Hex.encode(Secp256k1.xOnlyPubKey(secretKey))
            val id = computeId(pubkey, createdAt, kind, tags, content)
            val sig = Hex.encode(Secp256k1.sign(Hex.decode(id), secretKey, aux))
            return NostrEvent(id, pubkey, createdAt, kind, tags, content, sig)
        }

        /** 从 relay 推来的 JSON 解析；字段缺失或类型不对时返回 null。 */
        fun fromJson(obj: JSONObject): NostrEvent? {
            return try {
                val tagsArray = obj.optJSONArray("tags") ?: JSONArray()
                val tags = ArrayList<List<String>>(tagsArray.length())
                for (i in 0 until tagsArray.length()) {
                    val tagArray = tagsArray.optJSONArray(i) ?: continue
                    val tag = ArrayList<String>(tagArray.length())
                    for (j in 0 until tagArray.length()) {
                        tag.add(tagArray.optString(j, ""))
                    }
                    tags.add(tag)
                }
                val id = obj.optString("id", "")
                val pubkey = obj.optString("pubkey", "")
                val content = obj.optString("content", "")
                val sig = obj.optString("sig", "")
                if (id.isEmpty() || pubkey.isEmpty() || sig.isEmpty()) return null
                NostrEvent(
                    id = id,
                    pubkey = pubkey,
                    createdAt = obj.optLong("created_at", 0L),
                    kind = obj.optInt("kind", -1),
                    tags = tags,
                    content = content,
                    sig = sig
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/** 手写的 JSON 字符串转义与 tag 序列化，保证跨客户端可复现。 */
object NostrJson {

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (ch < ' ') {
                        sb.append("\\u")
                        val code = ch.code
                        for (shift in intArrayOf(12, 8, 4, 0)) {
                            sb.append("0123456789abcdef"[(code ushr shift) and 0xF])
                        }
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun tags(tags: List<List<String>>): String {
        val sb = StringBuilder()
        sb.append('[')
        tags.forEachIndexed { i, tag ->
            if (i > 0) sb.append(',')
            sb.append('[')
            tag.forEachIndexed { j, part ->
                if (j > 0) sb.append(',')
                sb.append(quote(part))
            }
            sb.append(']')
        }
        sb.append(']')
        return sb.toString()
    }
}
