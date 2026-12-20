package bck.xahz.app.demo.xhzmsg.nostr

import android.os.Handler
import android.os.Looper
import bck.xahz.app.demo.xhzmsg.data.ChannelIds
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 单个 relay 的 WebSocket 连接（NIP-01）。
 *
 * 订阅策略分两种：
 * - 增量：本机已有历史，REQ 带 since（往前多要 30 秒做过重叠，靠事件 id 去重）；
 * - 补齐：本机几乎没历史（新设备），REQ **不带 since**，从最新往前翻页（until），
 *   每页 100 条、最多 5 页、页间隔 900ms，翻完就停。
 *
 * 这样「新设备能不能看到老消息」就不再取决于别人是否在线，而取决于 relay 还留没留。
 */
class RelayClient(
    val url: String,
    private val identity: IdentityStore,
    private val listener: Listener
) {

    enum class State { OFFLINE, CONNECTING, CONNECTED, FAILED }

    interface Listener {
        fun onState(client: RelayClient, state: State, detail: String?)
        fun onEvent(client: RelayClient, event: NostrEvent, subscription: String)
        fun onEose(client: RelayClient, subscription: String)
        fun onPublish(client: RelayClient, eventId: String, accepted: Boolean, message: String?)
    }

    /** 一个订阅意图。presence 频道用固定 tag，kind 也不一样。 */
    data class ChannelRequest(
        val channelId: String,
        val since: Long,
        val fullBackfill: Boolean
    )

    @Volatile
    var state: State = State.OFFLINE
        private set

    @Volatile
    var lastError: String? = null
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var socket: WebSocket? = null
    private var shouldRun = false
    private var attempt = 0

    private var subscriptions: List<ChannelRequest> = emptyList()

    private class FetchState(
        val request: ChannelRequest,
        var pages: Int = 0,
        var pageCount: Int = 0,
        var oldest: Long = Long.MAX_VALUE,
        var done: Boolean = false
    )

    private val fetchStates = HashMap<String, FetchState>()

    /** 待发事件：只在断线积压时使用，上限有限，避免把公共节点当队列用。 */
    private val outbox = LinkedHashMap<String, NostrEvent>()
    private val sentIds = HashSet<String>()
    private val connecting = AtomicBoolean(false)

    fun setSubscriptions(list: List<ChannelRequest>) {
        subscriptions = list
        if (state == State.CONNECTED) sendSubscriptions()
    }

    fun start() {
        shouldRun = true
        connectNow()
    }

    fun stop() {
        shouldRun = false
        handler.removeCallbacksAndMessages(null)
        socket?.close(1000, "bye")
        socket = null
        updateState(State.OFFLINE, "已断开")
    }

    fun reconnectNow() {
        socket?.cancel()
        socket = null
        attempt = 0
        connectNow()
    }

    /** 不断线，只重新发一轮 REQ，把断档补回来（用在后台唤醒、对端上线）。 */
    fun refreshSubscriptions() {
        if (state == State.CONNECTED) sendSubscriptions()
    }

    private fun connectNow() {
        if (!shouldRun || !connecting.compareAndSet(false, true)) return
        updateState(State.CONNECTING, null)
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connecting.set(false)
                attempt = 0
                updateState(State.CONNECTED, null)
                sendSubscriptions()
                flushOutbox()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connecting.set(false)
                lastError = t.message ?: t.javaClass.simpleName
                updateState(State.FAILED, lastError)
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connecting.set(false)
                updateState(State.OFFLINE, "连接关闭($code)")
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!shouldRun) return
        val delay = minOf(60_000L, (1L shl minOf(attempt, 5)) * 2000L)
        attempt++
        handler.postDelayed({ connectNow() }, delay)
    }

    private fun updateState(newState: State, detail: String?) {
        state = newState
        listener.onState(this, newState, detail)
    }

    private fun tagOf(channelId: String): String =
        if (channelId == Presence.TAG_CHANNEL) Presence.TAG else ChannelIds.tagSlug(channelId)

    private fun kindOf(channelId: String): Int =
        if (channelId == Presence.TAG_CHANNEL) Presence.KIND else NostrEvent.KIND_TEXT_NOTE

    private fun sendSubscriptions() {
        val ws = socket ?: return
        fetchStates.clear()
        subscriptions.forEach { request ->
            val subId = subIdOf(request.channelId)
            val fetch = FetchState(request)
            fetchStates[subId] = fetch
            sendPage(ws, subId, fetch)
        }
    }

    private fun subIdOf(channelId: String): String = "x_" + channelId.take(24)

    private fun sendPage(ws: WebSocket, subId: String, fetch: FetchState) {
        val filter = JSONObject().apply {
            put("kinds", JSONArray().put(kindOf(fetch.request.channelId)))
            put("limit", PAGE_SIZE)
            if (fetch.request.since > 0 && !fetch.request.fullBackfill) {
                put("since", fetch.request.since)
            }
            if (fetch.pages > 0 && fetch.oldest > 0 && fetch.oldest != Long.MAX_VALUE) {
                put("until", fetch.oldest - 1)
            }
            put("#t", JSONArray().put(tagOf(fetch.request.channelId)))
        }
        val message = JSONArray().apply {
            put("REQ")
            put(subId)
            put(filter)
        }
        ws.send(message.toString())
    }

    fun publish(event: NostrEvent) {
        synchronized(outbox) {
            if (sentIds.contains(event.id)) return
        }
        val ws = socket
        if (state != State.CONNECTED || ws == null) {
            synchronized(outbox) {
                if (outbox.size < 100) outbox[event.id] = event
            }
            return
        }
        sendEvent(ws, event)
    }

    private fun sendEvent(ws: WebSocket, event: NostrEvent) {
        val message = JSONArray().apply {
            put("EVENT")
            put(JSONObject(event.toJson()))
        }
        if (ws.send(message.toString())) {
            synchronized(outbox) {
                sentIds.add(event.id)
                outbox.remove(event.id)
            }
        }
    }

    private fun flushOutbox() {
        val ws = socket ?: return
        val pending = synchronized(outbox) { outbox.values.toList() }
        pending.forEach { sendEvent(ws, it) }
    }

    private fun handleMessage(text: String) {
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return
        when (array.optString(0, "")) {
            "EVENT" -> {
                val subId = array.optString(1, "")
                val obj = array.optJSONObject(2) ?: return
                val event = NostrEvent.fromJson(obj) ?: return
                fetchStates[subId]?.let { fetch ->
                    fetch.pageCount++
                    if (event.createdAt in 1 until fetch.oldest) fetch.oldest = event.createdAt
                }
                listener.onEvent(this, event, subId)
            }
            "EOSE" -> {
                val subId = array.optString(1, "")
                val fetch = fetchStates[subId]
                if (fetch != null && fetch.request.fullBackfill &&
                    fetch.pageCount >= PAGE_SIZE && fetch.pages < MAX_PAGES
                ) {
                    fetch.pages++
                    fetch.pageCount = 0
                    val ws = socket
                    if (ws != null) {
                        // 翻页之间停一下，别把公共 relay 当爬虫刷。
                        handler.postDelayed({ sendPage(ws, subId, fetch) }, PAGE_DELAY_MS)
                    }
                } else {
                    fetch?.done = true
                }
                listener.onEose(this, subId)
            }
            "OK" -> listener.onPublish(
                this, array.optString(1, ""), array.optBoolean(2, false), array.optString(3, "")
            )
            "NOTICE" -> {
                lastError = array.optString(1, "")
                listener.onState(this, state, lastError)
            }
            "AUTH" -> handleAuth(array.optString(1, ""))
            "CLOSED" -> lastError = array.optString(2, "")
            else -> Unit
        }
    }

    /** NIP-42：有的 relay 要先证明「这个公钥确实是我」，不然 EVENT 直接被拒。 */
    private fun handleAuth(challenge: String) {
        if (challenge.isEmpty()) return
        val ws = socket ?: return
        val event = NostrEvent.create(
            secretKey = identity.secretKey,
            kind = NostrEvent.KIND_AUTH,
            tags = listOf(listOf("relay", url), listOf("challenge", challenge)),
            content = ""
        )
        ws.send(JSONArray().apply {
            put("AUTH")
            put(JSONObject(event.toJson()))
        }.toString())
    }

    companion object {
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 5
        const val PAGE_DELAY_MS = 900L

        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
