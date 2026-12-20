package bck.xahz.app.demo.xhzmsg.nostr

import android.os.Handler
import android.os.Looper
import bck.xahz.app.demo.xhzmsg.data.ArchiveWriter
import bck.xahz.app.demo.xhzmsg.data.ChatMessage
import bck.xahz.app.demo.xhzmsg.data.IdentityStore
import bck.xahz.app.demo.xhzmsg.data.MessageStore
import bck.xahz.app.demo.xhzmsg.data.RelayConfig
import java.util.concurrent.ExecutorService

/**
 * 多 relay 调度：发送 fan-out，接收合并去重。
 *
 * 公共 relay 是别人义务运维的，所以原则是「少打扰、但别丢消息」：
 * - 每个频道一个订阅；增量带 since，新设备补齐才翻页（100 条/页、最多 5 页、页间 900ms）；
 * - 补齐对同一频道 5 分钟内只做一次，避免反复重连时刷 relay；
 * - 断线积压最多 100 条，连上补发一次，不做定时重发；
 * - presence 心跳 90 秒一次，kind 20001 不落库，只用来判断「谁在线、谁比我新」。
 */
class RelayManager(
    private val config: RelayConfig,
    private val store: MessageStore,
    private val identity: IdentityStore,
    private val archive: ArchiveWriter,
    private val executor: ExecutorService,
    private val listener: Listener
) : RelayClient.Listener {

    interface Listener {
        fun onRelayStateChanged()
        fun onMessagesArrived(channelId: String)
        fun onPublishResult(eventId: String, delivered: Int, lastError: String?)
        fun onPeersChanged(count: Int)
    }

    private val main = Handler(Looper.getMainLooper())
    private val clients = LinkedHashMap<String, RelayClient>()
    private val seenEventIds = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val added = super.add(element)
            if (size > 5000) {
                val iterator = iterator()
                repeat(1000) { if (iterator.hasNext()) { iterator.next(); iterator.remove() } }
            }
            return added
        }
    }

    /** channelId -> 上次全量补齐时间，用来节流。 */
    private val lastBackfill = HashMap<String, Long>()
    /** 对端上线时触发的补同步，也要节流。 */
    private var lastPeerRefresh = 0L
    /** pubkey -> (看到的时刻, 心跳内容)。 */
    private val peers = HashMap<String, Pair<Long, Presence.Ping>>()

    @Volatile
    private var started = false

    private var channels: List<String> = emptyList()
    private var lastSeedWrite = 0L

    fun start() {
        if (started) return
        started = true
        config.ensureExternalFile()
        config.mergedRelays().forEach { entry ->
            clients.getOrPut(entry.url) { RelayClient(entry.url, identity, this) }
        }
        clients.values.forEach { it.start() }
        listener.onRelayStateChanged()
    }

    fun stop() {
        started = false
        clients.values.forEach { it.stop() }
        listener.onRelayStateChanged()
    }

    fun restart() {
        clients.values.forEach { it.stop() }
        clients.clear()
        started = false
        start()
    }

    fun updateChannels(channelIds: List<String>) {
        channels = channelIds
        val snapshot = clients.values.toList()
        if (snapshot.isEmpty()) {
            // 还没连上：先把频道记下来，start() 之后会按需订阅。
            return
        }
        executor.execute {
            val requests = buildRequests(channelIds)
            snapshot.forEach { it.setSubscriptions(requests) }
        }
    }

    /** 不断线，只重新 REQ 一轮（后台唤醒、对端上线、手动刷新都会走到这里）。 */
    fun refreshSubscriptions() {
        val snapshot = clients.values.toList()
        if (snapshot.isEmpty()) return
        val ids = channels
        executor.execute {
            val requests = buildRequests(ids, forceIncremental = true)
            snapshot.forEach { it.setSubscriptions(requests) }
        }
    }

    private fun buildRequests(ids: List<String>, forceIncremental: Boolean = false): List<RelayClient.ChannelRequest> {
        val now = System.currentTimeMillis()
        val requests = ids.map { id ->
            val latest = store.latestTimestamp(id)
            val count = store.countByChannel(id)
            val lastAt = lastBackfill[id] ?: 0L
            val wantBackfill = !forceIncremental && count < 100 && (now - lastAt) > BACKFILL_COOLDOWN_MS
            if (wantBackfill) lastBackfill[id] = now
            RelayClient.ChannelRequest(
                channelId = id,
                since = if (latest > 0) maxOf(0L, latest - 30) else 0L,
                fullBackfill = wantBackfill
            )
        }
        return requests + RelayClient.ChannelRequest(Presence.TAG_CHANNEL, 0L, false)
    }

    fun relayCount(): Int = clients.size

    fun connectedCount(): Int = clients.values.count { it.state == RelayClient.State.CONNECTED }

    fun peerCount(): Int {
        val now = System.currentTimeMillis()
        return peers.count { now - it.value.first <= Presence.ONLINE_WINDOW_MS }
    }

    fun statuses(): List<Status> = clients.values.map { Status(it.url, it.state, it.lastError) }

    data class Status(val url: String, val state: RelayClient.State, val detail: String?)

    /** 发一条事件到所有 relay。返回实际在线的节点数。 */
    fun publish(event: NostrEvent): Int {
        var delivered = 0
        clients.values.forEach { client ->
            if (client.state == RelayClient.State.CONNECTED) delivered++
            client.publish(event)
        }
        return delivered
    }

    fun publishPresence(latestByChannel: Map<String, Long>) {
        if (!started || connectedCount() == 0) return  // 离线时不堆心跳，连上后发新的那条就够了
        val latest = latestByChannel.values.maxOrNull() ?: 0L
        val content = Presence.encode(identity, latest, channels)
        val event = NostrEvent.create(
            secretKey = identity.secretKey,
            kind = Presence.KIND,
            tags = listOf(listOf("t", Presence.TAG)),
            content = content
        )
        publish(event)
    }

    override fun onState(client: RelayClient, state: RelayClient.State, detail: String?) {
        if (state == RelayClient.State.CONNECTED) {
            executor.execute {
                runCatching {
                    store.recordSeed(client.url, "runtime", System.currentTimeMillis())
                    val now = System.currentTimeMillis()
                    if (now - lastSeedWrite > 30_000L) {
                        lastSeedWrite = now
                        config.writeSeedFile()
                    }
                }
            }
        }
        main.post { listener.onRelayStateChanged() }
    }

    override fun onEvent(client: RelayClient, event: NostrEvent, subscription: String) {
        if (event.kind == Presence.KIND) {
            handlePresence(event)
            return
        }
        synchronized(seenEventIds) {
            if (!seenEventIds.add(event.id)) return
        }
        executor.execute {
            val channelId = MessageCodec.channelOf(event) ?: return@execute
            val now = System.currentTimeMillis() / 1000
            if (event.createdAt <= 0L || event.createdAt > now + 600) return@execute
            if (!event.verify()) return@execute
            val payload = MessageCodec.decode(event.content) ?: return@execute
            // 展示名里的后缀永远取自签名公钥，不信任正文里自称的后缀 —— 冒充一眼能看出来。
            val displayName = payload.nickname + "·" + event.pubkey.takeLast(4)
            val message = ChatMessage(
                eventId = event.id,
                channel = channelId,
                pubkey = event.pubkey,
                nickname = displayName,
                createdAt = event.createdAt,
                body = payload.body,
                relay = client.url,
                pending = false,
                local = false
            )
            if (store.insertMessage(message)) {
                archive.append(listOf(message))
                main.post { listener.onMessagesArrived(channelId) }
            }
        }
    }

    private fun handlePresence(event: NostrEvent) {
        val now = System.currentTimeMillis()
        executor.execute {
            if (!event.verify()) return@execute
            val ping = Presence.decode(event.content) ?: return@execute
            val isNew = synchronized(peers) {
                val previous = peers[event.pubkey]
                peers[event.pubkey] = now to ping
                previous == null || previous.first < now - Presence.ONLINE_WINDOW_MS / 2
            }
            val online = peerCount()
            if (isNew) main.post { listener.onPeersChanged(online) }

            // 对端说自己有更新的消息：立刻补一轮增量，不用等下一次重连。
            val localLatest = ping.channels.maxOfOrNull { store.latestTimestamp(it) } ?: 0L
            if (ping.latestTs > localLatest + 5 && now - lastPeerRefresh > PEER_REFRESH_COOLDOWN_MS) {
                lastPeerRefresh = now
                main.post { refreshSubscriptions() }
            }
        }
    }

    override fun onEose(client: RelayClient, subscription: String) {
        // 翻页逻辑在 RelayClient 里；这里暂时不做额外动作。
    }

    override fun onPublish(client: RelayClient, eventId: String, accepted: Boolean, message: String?) {
        if (accepted) {
            executor.execute { store.markDelivered(eventId, client.url) }
        }
        main.post {
            listener.onPublishResult(eventId, connectedCount(), if (accepted) null else message)
        }
    }

    companion object {
        const val BACKFILL_COOLDOWN_MS = 5 * 60 * 1000L
        const val PEER_REFRESH_COOLDOWN_MS = 30 * 1000L
    }
}
