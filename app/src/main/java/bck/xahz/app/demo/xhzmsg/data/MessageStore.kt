package bck.xahz.app.demo.xhzmsg.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** 一条聊天记录。eventId 是 Nostr 事件 id，天然去重。 */
data class ChatMessage(
    val eventId: String,
    val channel: String,
    val pubkey: String,
    val nickname: String,
    val createdAt: Long,
    val body: String,
    val relay: String?,
    val pending: Boolean,
    val local: Boolean
)

data class Channel(val id: String, val name: String, val createdAt: Long)

data class SeedRelay(val url: String, val source: String, val addedAt: Long, val lastOkAt: Long)

/**
 * 本地全量缓存。设计上「本地库才是主库」：消息一进来先落库，界面只读库；
 * relay 只是同步通道，掉了也不影响历史。
 */
class MessageStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE channels (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE messages (
                event_id TEXT PRIMARY KEY,
                channel TEXT NOT NULL,
                pubkey TEXT NOT NULL,
                nickname TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                body TEXT NOT NULL,
                relay TEXT,
                pending INTEGER NOT NULL DEFAULT 0,
                local INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_messages_channel ON messages(channel, created_at)")
        db.execSQL(
            """
            CREATE TABLE seeds (
                url TEXT PRIMARY KEY,
                source TEXT NOT NULL,
                added_at INTEGER NOT NULL,
                last_ok_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        addChannelInternal(db, Channel(LOBBY_ID, "lobby", System.currentTimeMillis()))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 第一版没有迁移逻辑；后续升级按 oldVersion 逐个 ALTER，不做破坏性重建。
    }

    /**
     * lobby 是硬性默认频道：每次启动都检查一次，被删掉也会补回来。
     * 其它频道不再预置 —— 现在「输入频道 id 就加入」，预置反而会误导。
     */
    fun ensureDefaultChannels() {
        addChannelInternal(writableDatabase, Channel(LOBBY_ID, "lobby", System.currentTimeMillis()))
    }

    fun channelById(id: String): Channel? = readableDatabase.rawQuery(
        "SELECT id, name, created_at FROM channels WHERE id = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) Channel(it.getString(0), it.getString(1), it.getLong(2)) else null }

    /**
     * 「加入频道」：输入什么就当什么 id，本地有就复用，没有就建。
     * 真正决定看到哪些消息的是 relay 上的 tag，所以不存在「创建」这一步。
     */
    fun joinChannel(input: String): Channel {
        val trimmed = input.trim()
        val id = ChannelIds.slug(trimmed)
        channelById(id)?.let { return it }
        val channel = Channel(id, if (trimmed.isEmpty()) id else trimmed, System.currentTimeMillis())
        addChannelInternal(writableDatabase, channel)
        return channel
    }

    fun channels(): List<Channel> {
        val result = ArrayList<Channel>()
        readableDatabase.rawQuery(
            "SELECT id, name, created_at FROM channels ORDER BY created_at ASC", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(Channel(cursor.getString(0), cursor.getString(1), cursor.getLong(2)))
            }
        }
        return result
    }

    fun addChannel(name: String): Channel {
        val id = ChannelIds.slug(name)
        val channel = Channel(id, name.trim(), System.currentTimeMillis())
        addChannelInternal(writableDatabase, channel)
        return channel
    }

    private fun addChannelInternal(db: SQLiteDatabase, channel: Channel) {
        val values = ContentValues().apply {
            put("id", channel.id)
            put("name", channel.name)
            put("created_at", channel.createdAt)
        }
        db.insertWithOnConflict("channels", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun importChannel(id: String, name: String, createdAt: Long) {
        addChannelInternal(writableDatabase, Channel(id, name, createdAt))
    }

    fun deleteChannel(id: String) {
        writableDatabase.delete("channels", "id = ?", arrayOf(id))
        writableDatabase.delete("messages", "channel = ?", arrayOf(id))
    }

    /** 返回 true 表示这条是新消息（之前没存过）。 */
    fun insertMessage(message: ChatMessage): Boolean {
        val values = ContentValues().apply {
            put("event_id", message.eventId)
            put("channel", message.channel)
            put("pubkey", message.pubkey)
            put("nickname", message.nickname)
            put("created_at", message.createdAt)
            put("body", message.body)
            put("relay", message.relay)
            put("pending", if (message.pending) 1 else 0)
            put("local", if (message.local) 1 else 0)
        }
        return writableDatabase.insertWithOnConflict(
            "messages", null, values, SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    fun messages(channel: String, limit: Int = 400): List<ChatMessage> {
        val result = ArrayList<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT event_id, channel, pubkey, nickname, created_at, body, relay, pending, local " +
                "FROM messages WHERE channel = ? ORDER BY created_at DESC LIMIT ?",
            arrayOf(channel, limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursorToMessage(cursor))
            }
        }
        result.reverse()
        return result
    }

    fun allMessages(): List<ChatMessage> {
        val result = ArrayList<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT event_id, channel, pubkey, nickname, created_at, body, relay, pending, local " +
                "FROM messages ORDER BY created_at ASC", null
        ).use { cursor ->
            while (cursor.moveToNext()) result.add(cursorToMessage(cursor))
        }
        return result
    }

    fun markDelivered(eventId: String, relay: String?) {
        val values = ContentValues().apply {
            put("pending", 0)
            if (relay != null) put("relay", relay)
        }
        writableDatabase.update("messages", values, "event_id = ?", arrayOf(eventId))
    }

    fun deleteMessage(eventId: String) {
        writableDatabase.delete("messages", "event_id = ?", arrayOf(eventId))
    }

    fun countByChannel(channel: String): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM messages WHERE channel = ?", arrayOf(channel)
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun totalCount(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM messages", null
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** 上次看到的最晚时间戳，用于向 relay 请求增量。 */
    fun latestTimestamp(channel: String): Long = readableDatabase.rawQuery(
        "SELECT MAX(created_at) FROM messages WHERE channel = ?", arrayOf(channel)
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L }

    fun recordSeed(url: String, source: String, lastOkAt: Long) {
        // 老版本 Android 的 SQLite 不支持 UPSERT 语法，这里手动判断一下。
        val existing = readableDatabase.rawQuery(
            "SELECT added_at FROM seeds WHERE url = ?", arrayOf(url)
        ).use { if (it.moveToFirst()) it.getLong(0) else -1L }
        val db = writableDatabase
        if (existing >= 0) {
            db.execSQL(
                "UPDATE seeds SET source = ?, last_ok_at = ? WHERE url = ?",
                arrayOf(source, lastOkAt, url)
            )
        } else {
            val values = ContentValues().apply {
                put("url", url)
                put("source", source)
                put("added_at", System.currentTimeMillis())
                put("last_ok_at", lastOkAt)
            }
            db.insertWithOnConflict("seeds", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun seeds(): List<SeedRelay> {
        val result = ArrayList<SeedRelay>()
        readableDatabase.rawQuery(
            "SELECT url, source, added_at, last_ok_at FROM seeds ORDER BY last_ok_at DESC", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    SeedRelay(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3))
                )
            }
        }
        return result
    }

    private fun cursorToMessage(cursor: Cursor): ChatMessage = ChatMessage(
        eventId = cursor.getString(0),
        channel = cursor.getString(1),
        pubkey = cursor.getString(2),
        nickname = cursor.getString(3),
        createdAt = cursor.getLong(4),
        body = cursor.getString(5),
        relay = if (cursor.isNull(6)) null else cursor.getString(6),
        pending = cursor.getInt(7) != 0,
        local = cursor.getInt(8) != 0
    )

    companion object {
        const val LOBBY_ID = "lobby"
        private const val DB_NAME = "xhzmsg.db"
        private const val DB_VERSION = 1
    }
}

/** 频道名 -> relay 上的 tag 标识。中文频道名会被压成稳定的 ASCII 短 id。 */
object ChannelIds {

    fun slug(name: String): String {
        val ascii = name.trim().lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }
        if (ascii.length >= 2) return ascii.take(24)
        var hash = 0
        for (ch in name.trim()) hash = hash * 31 + ch.code
        val unsigned = hash.toLong() and 0xFFFFFFFFL
        return "ch" + unsigned.toString(16)
    }

    /** relay 订阅与事件 tag 统一用 "xhzmsg_" 前缀。 */
    fun tagSlug(channelId: String): String = "xhzmsg_$channelId"
}
