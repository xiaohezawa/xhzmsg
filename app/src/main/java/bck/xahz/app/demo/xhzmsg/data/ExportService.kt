package bck.xahz.app.demo.xhzmsg.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ExportResult(val file: File, val count: Int)

data class ImportResult(val added: Int, val newChannels: Int)

/**
 * 历史导出/导入 + 种子包导出。
 *
 * 「尽量把服务器该存的数据平铺到客户端里」的落点：本地库才是主库，
 * 导出的 JSON 是完整快照，可以丢给另一台设备导入，也可以当备份。
 */
class ExportService(
    private val context: Context,
    private val store: MessageStore,
    private val identity: IdentityStore,
    private val relayConfig: RelayConfig
) {

    private fun exportDir(): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").also { it.mkdirs() }

    fun exportHistory(): ExportResult {
        val channels = store.channels()
        val messages = store.allMessages()

        val channelArray = JSONArray()
        channels.forEach { channel ->
            channelArray.put(JSONObject().apply {
                put("id", channel.id)
                put("name", channel.name)
                put("created_at", channel.createdAt)
            })
        }
        val messageArray = JSONArray()
        messages.forEach { message ->
            messageArray.put(JSONObject().apply {
                put("id", message.eventId)
                put("channel", message.channel)
                put("pubkey", message.pubkey)
                put("nickname", message.nickname)
                put("created_at", message.createdAt)
                put("body", message.body)
                put("pending", message.pending)
            })
        }
        val root = JSONObject().apply {
            put("app", "xhzmsg")
            put("kind", "history")
            put("version", 1)
            put("exported_at", System.currentTimeMillis())
            put("identity", JSONObject().apply {
                put("pubkey", identity.pubkeyHex)
                put("nickname", identity.nickname)
            })
            put("channels", channelArray)
            put("messages", messageArray)
        }
        val stamp = System.currentTimeMillis()
        val file = File(exportDir(), "xhzmsg-history-$stamp.json")
        file.writeText(root.toString(2))
        return ExportResult(file, messages.size)
    }

    fun importHistory(file: File): ImportResult {
        val root = JSONObject(file.readText())
        val existing = store.channels().map { it.id }.toMutableSet()
        var newChannels = 0

        val channels = root.optJSONArray("channels")
        if (channels != null) {
            for (i in 0 until channels.length()) {
                val obj = channels.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val name = obj.optString("name", "")
                if (id.isEmpty() || name.isEmpty()) continue
                if (existing.add(id)) {
                    store.importChannel(id, name, obj.optLong("created_at", System.currentTimeMillis()))
                    newChannels++
                }
            }
        }

        var added = 0
        val messages = root.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until messages.length()) {
            val obj = messages.optJSONObject(i) ?: continue
            val id = obj.optString("id", "")
            if (id.isEmpty()) continue
            val channel = obj.optString("channel", "lobby")
            if (existing.add(channel)) {
                store.importChannel(channel, channel, System.currentTimeMillis())
                newChannels++
            }
            val inserted = store.insertMessage(
                ChatMessage(
                    eventId = id,
                    channel = channel,
                    pubkey = obj.optString("pubkey", ""),
                    nickname = obj.optString("nickname", "导入的消息"),
                    createdAt = obj.optLong("created_at", 0L),
                    body = obj.optString("body", ""),
                    relay = null,
                    pending = false,
                    local = false
                )
            )
            if (inserted) added++
        }
        return ImportResult(added, newChannels)
    }

    fun exportSeeds(): ExportResult {
        relayConfig.writeSeedFile()
        val seeds = store.seeds()
        val array = JSONArray()
        relayConfig.mergedRelays().forEach { entry ->
            val match = seeds.firstOrNull { it.url == entry.url }
            array.put(JSONObject().apply {
                put("url", entry.url)
                put("source", entry.source)
                put("last_ok_at", match?.lastOkAt ?: 0L)
            })
        }
        val root = JSONObject().apply {
            put("app", "xhzmsg")
            put("kind", "relay-seeds")
            put("version", 1)
            put("generated_at", System.currentTimeMillis())
            put("note", "下次构建前用 tools/merge-seeds.py 并入 app/src/main/res/raw/default_relays.json")
            put("relays", array)
        }
        val file = File(exportDir(), "xhzmsg-seeds-${System.currentTimeMillis()}.json")
        file.writeText(root.toString(2))
        return ExportResult(file, array.length())
    }
}
