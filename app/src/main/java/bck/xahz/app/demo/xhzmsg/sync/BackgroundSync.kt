package bck.xahz.app.demo.xhzmsg.sync

import bck.xahz.app.demo.xhzmsg.data.ArchiveWriter
import bck.xahz.app.demo.xhzmsg.data.ChatMessage
import bck.xahz.app.demo.xhzmsg.data.ChannelIds
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import bck.xahz.app.demo.xhzmsg.data.MessageStore
import bck.xahz.app.demo.xhzmsg.data.RelayConfig
import bck.xahz.app.demo.xhzmsg.nostr.MessageCodec
import bck.xahz.app.demo.xhzmsg.nostr.NostrEvent
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 后台补同步：App 不在前台时，由 WorkManager 每 15 分钟叫醒一次，
 * 连最多 4 个 relay，对每个已加入的频道做一轮增量 REQ（since = 本地最新 - 120 秒），
 * 收完 EOSE 就断开，不做常驻连接。
 *
 * 这样「别人说话时我没开 app」不再是丢消息的理由 —— 只要 relay 还留着，
 * 下一次唤醒就能补回来。
 */
class BackgroundSync(
    private val store: MessageStore,
    private val config: RelayConfig,
    private val identity: IdentityStore,
    private val archive: ArchiveWriter
) {

    data class Report(val relaysTried: Int, val relaysOk: Int, val added: Int, val channels: Int)

    fun runOnce(timeoutMs: Long = 30_000L): Report {
        val channels = store.channels().map { it.id }
        if (channels.isEmpty()) return Report(0, 0, 0, 0)
        // 只用前 4 个节点：后台唤醒要轻，不能把列表里所有节点都敲一遍。
        val relays = config.mergedRelays().take(4)
        val deadline = System.currentTimeMillis() + timeoutMs
        var ok = 0
        var added = 0
        for (entry in relays) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining < 3000L) break
            val got = runCatching {
                fetchFromRelay(entry.url, channels, minOf(remaining, 12_000L))
            }.getOrNull()
            if (got != null) {
                ok++
                added += got
            }
        }
        return Report(relays.size, ok, added, channels.size)
    }

    private fun fetchFromRelay(url: String, channels: List<String>, timeoutMs: Long): Int? {
        val latch = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val added = Collections.synchronizedList(ArrayList<ChatMessage>())
        val eose = java.util.concurrent.atomic.AtomicInteger(channels.size)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                channels.forEach { channelId ->
                    val since = maxOf(0L, store.latestTimestamp(channelId) - 120L)
                    val filter = JSONObject().apply {
                        put("kinds", JSONArray().put(NostrEvent.KIND_TEXT_NOTE))
                        put("limit", 200)
                        if (since > 0) put("since", since)
                        put("#t", JSONArray().put(ChannelIds.tagSlug(channelId)))
                    }
                    webSocket.send(JSONArray().apply {
                        put("REQ")
                        put("bg_$channelId")
                        put(filter)
                    }.toString())
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val array = runCatching { JSONArray(text) }.getOrNull() ?: return
                when (array.optString(0, "")) {
                    "EVENT" -> {
                        val event = NostrEvent.fromJson(array.optJSONObject(2) ?: return) ?: return
                        ingest(event)?.let { added.add(it) }
                    }
                    "EOSE" -> if (eose.decrementAndGet() <= 0) latch.countDown()
                    "CLOSED" -> latch.countDown()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                latch.countDown()
            }
        }

        val socket = client.newWebSocket(Request.Builder().url(url).build(), listener)
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        runCatching { socket.close(1000, "done") }
        runCatching {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
        if (!finished) return null
        archive.append(added.toList())
        return added.size
    }

    private fun ingest(event: NostrEvent): ChatMessage? {
        val channelId = MessageCodec.channelOf(event) ?: return null
        val now = System.currentTimeMillis() / 1000
        if (event.createdAt <= 0L || event.createdAt > now + 600) return null
        if (!event.verify()) return null
        val payload = MessageCodec.decode(event.content) ?: return null
        val message = ChatMessage(
            eventId = event.id,
            channel = channelId,
            pubkey = event.pubkey,
            nickname = payload.nickname + "·" + event.pubkey.takeLast(4),
            createdAt = event.createdAt,
            body = payload.body,
            relay = null,
            pending = false,
            local = false
        )
        return if (store.insertMessage(message)) message else null
    }
}
