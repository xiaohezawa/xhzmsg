package bck.xahz.app.demo.xhzmsg.sync

/**
 * 第一版刻意没有实现的三项能力，接口先摆在这里。
 *
 * 为什么先不做：
 * 1. 客户端直连同步（PeerSync）：需要 NAT 穿透 / 中继打洞 / 公网可达端口，
 *    小圈子里几乎没有设备有稳定公网入口；做出来大概率是「永远连不上」的代码。
 *    真要落地，得先有一个 STUN/TURN 或至少一个 rendezvous 服务，那又回到「要有服务器」。
 * 2. 外部存档节点（ArchiveStore）：公共的、匿名的、长期可写的存储很少，
 *    而把聊天记录塞进别人的免费接口，属于明确不该做的事。
 * 3. 节点经验共享（RelayGossip）：没有签名信任链时，节点列表会被投毒；
 *    第一版用「本地发现 + 种子文件导出」这种单向、可人工审阅的方式更安全。
 *
 * 这些都不是日志式的占位，而是明确的接口契约；后续实现时替换实现类即可，调用点已经留好
 * （见 MainActivity 的「关于」说明与 RelayManager 的 onEose）。
 */
interface PeerSync {
    // TODO(v2): 需要先选一个 rendezvous 方案（公共 relay 当信令，或局域网 mDNS 直连）。

    /** 上线后广播「我可以直连」的公告（Nostr 事件），返回公告的事件 id。 */
    // TODO(v2): 发布 ephemeral kind 事件（20000-29999），relay 不落库，正好当「我在线」的公告。
    fun advertise(endpoint: Endpoint): String

    /** 收到公告后尝试连接；失败必须静默返回 false，不允许弹窗骚扰。 */
    fun tryConnect(endpoint: Endpoint): Boolean

    /** 连接成功后交换各自缺失的事件 id 列表，再按需拉取。 */
    // TODO(v2): 按事件 id 做差集，只拉缺失部分；要限速，避免把对端当爬虫刷。
    fun syncMissing(remoteEventIds: List<String>): List<String>
}

data class Endpoint(val host: String, val port: Int, val publicKeyHex: String)

interface ArchiveStore {
    // TODO(v2): 只能接「自己的」存储（NAS、对象存储、朋友的服务器），不要往公共免费接口灌数据。

    /** 把事件推到外部存档（例如 IPFS、自建对象存储、朋友的 NAS）。 */
    fun push(events: List<String>): Boolean

    /** 新设备首次登录时按时间范围拉取存档。 */
    fun pull(sinceEpochSeconds: Long, untilEpochSeconds: Long): List<String>
}

interface RelayGossip {
    // TODO(v2): 分享事件要签名，接收方 UI 上必须显示来源、让用户确认后再写入 seeds。

    /** 把自己验证过能用的节点交给同伴（签名事件，接收方可选择是否采信）。 */
    fun share(relays: List<String>): String

    /** 合并对方分享的节点；必须由用户在界面上确认后才写入 seeds。 */
    fun merge(relayListEventJson: String): Int
}
