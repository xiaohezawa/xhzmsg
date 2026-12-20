package bck.xahz.app.demo.xhzmsg.nostr

import bck.xahz.app.demo.xhzmsg.crypto.MessageCipher
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 轻量的「我在线」心跳：kind 20001（ephemeral，relay 不落库），tag 用固定的 xhzmsg_presence。
 *
 * 它只解决两件事：
 * 1. 让人看得见「现在还有几台设备在线」；
 * 2. 发现对端比自己新时，立刻补一轮增量订阅（不用等下一次重连）。
 *
 * 消息本身仍然靠 relay 的历史补齐 —— 心跳不负责搬数据，
 * 因为客户端之间直连需要公网入口，这个项目不假装能做到。
 */
object Presence {

    const val KIND = 20001
    const val TAG = "xhzmsg_presence"
    const val TAG_CHANNEL = "__presence"
    const val HEARTBEAT_INTERVAL_MS = 90_000L
    const val ONLINE_WINDOW_MS = 240_000L

    data class Ping(val nickname: String, val latestTs: Long, val channels: List<String>)

    fun encode(identity: IdentityStore, latestTs: Long, channels: List<String>): String {
        val payload = JSONObject().apply {
            put("v", 1)
            put("n", identity.nickname)
            put("s", identity.shortSuffix)
            put("ts", latestTs)
            put("ch", JSONArray(channels))
        }
        return MessageCipher.encrypt(payload.toString())
    }

    fun decode(content: String): Ping? {
        val plain = MessageCipher.decrypt(content) ?: return null
        return runCatching {
            val obj = JSONObject(plain)
            val channels = ArrayList<String>()
            obj.optJSONArray("ch")?.let { array ->
                for (i in 0 until array.length()) channels.add(array.optString(i, ""))
            }
            Ping(
                nickname = obj.optString("n", "?"),
                latestTs = obj.optLong("ts", 0L),
                channels = channels.filter { it.isNotEmpty() }
            )
        }.getOrNull()
    }
}
