package bck.xahz.app.demo.xhzmsg.nostr

import bck.xahz.app.demo.xhzmsg.crypto.MessageCipher
import bck.xahz.app.demo.xhzmsg.data.ChannelIds
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import org.json.JSONObject

/**
 * 应用自己的消息格式。relay 只看得到「一条 kind 1 事件，带个 t tag」，
 * 内容全是密文；真正的频道、昵称、正文都在密文里。
 */
object MessageCodec {

    data class Payload(
        val nickname: String,
        val body: String,
        val channel: String,
        val sentAt: Long,
        val pubkeyShort: String
    )

    /** 每条消息都带：频道 tag（relay 侧可订阅）、客户端标识 tag。 */
    fun tagsFor(channelId: String): List<List<String>> = listOf(
        listOf("t", ChannelIds.tagSlug(channelId)),
        listOf("client", "xhzmsg")
    )

    fun encode(identity: IdentityStore, channelId: String, body: String, now: Long): String {
        val payload = JSONObject().apply {
            put("v", 1)
            put("n", identity.nickname)
            put("s", identity.shortSuffix)
            put("t", body)
            put("c", channelId)
            put("ts", now)
        }
        return MessageCipher.encrypt(payload.toString())
    }

    fun decode(content: String): Payload? {
        val plain = MessageCipher.decrypt(content) ?: return null
        return runCatching {
            val obj = JSONObject(plain)
            val body = obj.optString("t", "")
            if (body.isEmpty()) return null
            Payload(
                nickname = obj.optString("n", "未知").take(24),
                body = body,
                channel = obj.optString("c", "lobby"),
                sentAt = obj.optLong("ts", 0L),
                pubkeyShort = obj.optString("s", "").take(8)
            )
        }.getOrNull()
    }

    fun channelOf(event: NostrEvent): String? {
        val tag = event.tags.firstOrNull { it.size >= 2 && it[0] == "t" }?.get(1) ?: return null
        if (!tag.startsWith("xhzmsg_")) return null
        return tag.removePrefix("xhzmsg_")
    }
}
