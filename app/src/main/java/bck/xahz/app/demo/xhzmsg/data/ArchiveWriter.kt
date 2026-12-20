package bck.xahz.app.demo.xhzmsg.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 第三层存档：relay 之外、SQLite 之外，再落一份人可以带走的纯文本存档。
 *
 * 文件是 JSON Lines（一行一条），追加写，不重写、不压缩，坏一行不影响其它行。
 * 放在 /sdcard/Android/data/<包名>/files/exports/archive.jsonl，
 * 卸载 app 前把整个 exports 目录拷走，历史就还在。
 */
class ArchiveWriter(private val context: Context) {

    private val appended = HashSet<String>()

    private fun archiveFile(): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports")
        dir.mkdirs()
        return File(dir, "archive.jsonl")
    }

    fun file(): File = archiveFile()

    @Synchronized
    fun append(messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        val file = archiveFile()
        if (appended.isEmpty() && file.exists()) {
            // 冷启动时把已有 id 读进来（只读最后 4000 行，避免大文件拖慢启动）。
            runCatching {
                file.readLines().takeLast(4000).forEach { line ->
                    runCatching { JSONObject(line).optString("id", "") }
                        .getOrNull()?.takeIf { it.isNotEmpty() }?.let { appended.add(it) }
                }
            }
        }
        val fresh = messages.filter { appended.add(it.eventId) }
        if (fresh.isEmpty()) return
        file.appendText(fresh.joinToString("") { line(it) })
    }

    private fun line(message: ChatMessage): String = JSONObject().apply {
        put("id", message.eventId)
        put("channel", message.channel)
        put("pubkey", message.pubkey)
        put("nickname", message.nickname)
        put("created_at", message.createdAt)
        put("body", message.body)
    }.toString() + "\n"
}
