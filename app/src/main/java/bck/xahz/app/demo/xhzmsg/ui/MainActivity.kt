package bck.xahz.app.demo.xhzmsg.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import bck.xahz.app.demo.xhzmsg.AppContainer
import bck.xahz.app.demo.xhzmsg.R
import bck.xahz.app.demo.xhzmsg.ThemePrefs
import bck.xahz.app.demo.xhzmsg.XhzApp
import bck.xahz.app.demo.xhzmsg.data.Channel
import bck.xahz.app.demo.xhzmsg.data.ChatMessage
import bck.xahz.app.demo.xhzmsg.nostr.MessageCodec
import bck.xahz.app.demo.xhzmsg.nostr.NostrEvent
import bck.xahz.app.demo.xhzmsg.nostr.Presence
import bck.xahz.app.demo.xhzmsg.nostr.RelayProbe
import bck.xahz.app.demo.xhzmsg.nostr.RelayClient
import bck.xahz.app.demo.xhzmsg.nostr.RelayManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import java.util.concurrent.Executors
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File

class MainActivity : AppCompatActivity(), RelayManager.Listener {

    private lateinit var container: AppContainer
    private lateinit var relayManager: RelayManager
    private lateinit var adapter: MessageAdapter

    private lateinit var drawer: DrawerLayout
    private lateinit var mainRoot: LinearLayout

    /** 体检结果：url -> 分类结果。启动时并发探一遍，之后可在菜单里单独重测。 */
    private val health = LinkedHashMap<String, RelayProbe.Result>()
    private var probing = false
    private var lastProbeAt = 0L
    private lateinit var navView: NavigationView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var messagesView: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var input: EditText
    private lateinit var sendButton: FloatingActionButton
    private lateinit var relayText: TextView
    private lateinit var relayDot: View

    private val main = Handler(Looper.getMainLooper())
    private var channels: List<Channel> = emptyList()
    private var current: Channel? = null
    private var pendingReload = false

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        container.ioExecutor.execute {
            val result = runCatching {
                val temp = File(cacheDir, "import-${System.currentTimeMillis()}.json")
                contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("读不到文件")
                container.exportService.importHistory(temp)
            }
            main.post {
                result.onSuccess { (added, newChannels) ->
                    toast("导入完成：$added 条消息，$newChannels 个新频道")
                    reloadChannels()
                    current?.let { reloadMessages(it) }
                }.onFailure { toast("导入失败：${it.message}") }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as XhzApp).container
        setContentView(R.layout.activity_main)

        drawer = findViewById(R.id.drawer)
        navView = findViewById(R.id.nav)
        toolbar = findViewById(R.id.toolbar)
        messagesView = findViewById(R.id.messages)
        emptyView = findViewById(R.id.empty)
        mainRoot = findViewById(R.id.main_root)
        input = findViewById(R.id.input)
        sendButton = findViewById(R.id.send)
        relayText = findViewById(R.id.relay_text)
        relayDot = findViewById(R.id.relay_dot)

        adapter = MessageAdapter(this) { container.identity.pubkeyHex }
        messagesView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        messagesView.adapter = adapter

        relayManager = RelayManager(
            container.relayConfig,
            container.messageStore,
            container.identity,
            container.archive,
            container.ioExecutor,
            this
        )

        toolbar.setNavigationOnClickListener { drawer.openDrawer(GravityCompat.START) }
        sendButton.setOnClickListener { sendCurrent() }
        attachNavHeader()
        applyWindowInsets()

        reloadChannels()
        refreshRelayBar()
    }

    override fun onStart() {
        super.onStart()
        relayManager.start()
        relayManager.updateChannels(channels.map { it.id })
        probeRelays()
        main.post(heartbeat)
    }

    override fun onStop() {
        main.removeCallbacks(heartbeat)
        relayManager.stop()
        super.onStop()
    }

    /**
     * 前台心跳：90 秒一次 presence，顺便每 6 分钟补一轮增量订阅。
     * 退到后台由 WorkManager 接手（15 分钟一次），两条线互不重叠。
     */
    private val heartbeat = object : Runnable {
        private var ticks = 0
        override fun run() {
            if (isFinishing) return
            ticks++
            val snapshot = channels.map { it.id }
            container.ioExecutor.execute {
                val latest = snapshot.associateWith { container.messageStore.latestTimestamp(it) }
                relayManager.publishPresence(latest)
            }
            if (ticks % 4 == 0) relayManager.refreshSubscriptions()
            main.postDelayed(this, Presence.HEARTBEAT_INTERVAL_MS)
        }
    }

    // ---------------------------------------------------------------- 导航

    private fun attachNavHeader() {
        val header = navView.getHeaderView(0)
        header.findViewById<TextView>(R.id.identity_name).text = container.identity.uniqueName
        header.findViewById<TextView>(R.id.identity_pubkey).text = container.identity.pubkeyHex
        header.findViewById<TextView>(R.id.identity_avatar).text =
            container.identity.nickname.take(1)
        header.findViewById<TextView>(R.id.identity_copy).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("pubkey", container.identity.pubkeyHex))
            toast("公钥已复制")
        }
    }

    private fun reloadChannels() {
        container.ioExecutor.execute {
            val list = runCatching { container.messageStore.channels() }.getOrDefault(emptyList())
            main.post {
                channels = list
                buildNavMenu()
                if (current == null || list.none { it.id == current!!.id }) {
                    list.firstOrNull()?.let { selectChannel(it) }
                }
                relayManager.updateChannels(list.map { it.id })
            }
        }
    }

    private fun buildNavMenu() {
        val menu = navView.menu
        menu.clear()
        channels.forEachIndexed { index, channel ->
            val item = menu.add(MENU_GROUP_CHANNEL, MENU_CHANNEL_BASE + index, index, "# ${channel.name}")
            item.isCheckable = true
            if (channel.id == current?.id) item.isChecked = true
        }
        menu.setGroupCheckable(MENU_GROUP_CHANNEL, true, true)
        menu.add(MENU_GROUP_ACTION, MENU_JOIN_CHANNEL, 101, getString(R.string.join_channel))
        menu.add(MENU_GROUP_ACTION, MENU_MANAGE_CHANNELS, 102, getString(R.string.manage_channels))
        menu.add(MENU_GROUP_ACTION, MENU_EXPORT_HISTORY, 103, getString(R.string.export_history))
        menu.add(MENU_GROUP_ACTION, MENU_IMPORT_HISTORY, 104, getString(R.string.import_history))
        menu.add(MENU_GROUP_ACTION, MENU_EXPORT_SEEDS, 105, getString(R.string.export_seeds))
        menu.add(MENU_GROUP_ACTION, MENU_EXPORT_ARCHIVE, 111, getString(R.string.export_archive))
        menu.add(MENU_GROUP_ACTION, MENU_RELAY_STATUS, 106, getString(R.string.relay_status))
        menu.add(MENU_GROUP_ACTION, MENU_NICKNAME, 107, getString(R.string.edit_nickname))
        menu.add(MENU_GROUP_ACTION, MENU_THEME, 108, getString(R.string.theme))
        menu.add(MENU_GROUP_ACTION, MENU_RECONNECT, 109, getString(R.string.reconnect))
        menu.add(MENU_GROUP_ACTION, MENU_ABOUT, 110, getString(R.string.about))

        navView.setNavigationItemSelectedListener { item ->
            handleNavItem(item.itemId)
            true
        }
    }

    private fun handleNavItem(id: Int) {
        if (id in MENU_CHANNEL_BASE until MENU_CHANNEL_BASE + channels.size) {
            selectChannel(channels[id - MENU_CHANNEL_BASE])
            drawer.closeDrawer(GravityCompat.START)
            return
        }
        drawer.closeDrawer(GravityCompat.START)
        when (id) {
            MENU_JOIN_CHANNEL -> promptJoinChannel()
            MENU_MANAGE_CHANNELS -> promptManageChannels()
            MENU_EXPORT_HISTORY -> exportHistory()
            MENU_IMPORT_HISTORY -> importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            MENU_EXPORT_SEEDS -> exportSeeds()
            MENU_EXPORT_ARCHIVE -> exportArchive()
            MENU_RELAY_STATUS -> showRelayStatus()
            MENU_NICKNAME -> promptNickname()
            MENU_THEME -> promptTheme()
            MENU_RECONNECT -> {
                relayManager.restart()
                toast("正在重连")
            }
            MENU_ABOUT -> showAbout()
        }
    }

    private fun selectChannel(channel: Channel) {
        current = channel
        toolbar.title = "# ${channel.name}"
        buildNavMenu()
        reloadMessages(channel)
    }

    // ---------------------------------------------------------------- 消息

    private fun reloadMessages(channel: Channel) {
        container.ioExecutor.execute {
            val list = runCatching { container.messageStore.messages(channel.id) }
                .getOrDefault(emptyList())
            main.post {
                if (current?.id != channel.id) return@post
                adapter.submit(list)
                emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                if (list.isNotEmpty()) messagesView.scrollToPosition(list.size - 1)
            }
        }
    }

    private fun sendCurrent() {
        val channel = current ?: return
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        val identity = container.identity
        container.ioExecutor.execute {
            val nowMillis = System.currentTimeMillis()
            val event = runCatching {
                NostrEvent.create(
                    secretKey = identity.secretKey,
                    kind = NostrEvent.KIND_TEXT_NOTE,
                    tags = MessageCodec.tagsFor(channel.id),
                    content = MessageCodec.encode(identity, channel.id, text, nowMillis),
                    createdAt = nowMillis / 1000
                )
            }.getOrNull()
            if (event == null) {
                main.post { toast("消息签名失败，未发送") }
                return@execute
            }
            val own = ChatMessage(
                eventId = event.id,
                channel = channel.id,
                pubkey = identity.pubkeyHex,
                nickname = identity.uniqueName,
                createdAt = event.createdAt,
                body = text,
                relay = null,
                pending = true,
                local = true
            )
            container.messageStore.insertMessage(own)
            container.archive.append(listOf(own))
            val delivered = relayManager.publish(event)
            main.post {
                reloadMessages(channel)
                if (delivered == 0) {
                    toast("节点暂时都连不上，消息已存在本地，连上后会补发")
                }
            }
        }
    }

    // ---------------------------------------------------------------- 菜单动作

    private fun promptJoinChannel() {
        val wrapper = TextInputLayout(this).apply {
            hint = "频道 ID（英文/数字，例如 lobby、night）"
            setPadding(24, 8, 24, 0)
        }
        val edit = TextInputEditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT }
        wrapper.addView(edit)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.join_channel)
            .setMessage("输入频道 ID 就直接订阅这个频道：relay 上本来就有这个频道，那就是加入；没有，那就是它了。不搞单独的创建流程。")
            .setView(wrapper)
            .setNegativeButton("取消", null)
            .setPositiveButton("加入") { _, _ ->
                val raw = edit.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) return@setPositiveButton
                container.ioExecutor.execute {
                    val channel = container.messageStore.joinChannel(raw)
                    main.post {
                        reloadChannels()
                        selectChannel(channel)
                        toast("已加入 #${channel.name}（tag xhzmsg_${channel.id}）")
                    }
                }
            }
            .show()
    }

    private fun exportArchive() {
        container.ioExecutor.execute {
            val result = runCatching {
                val file = container.archive.file()
                if (!file.exists()) file.writeText("")
                file
            }
            main.post {
                result.onSuccess { shareFile(it, "application/octet-stream") }
                    .onFailure { toast("导出存档失败：${it.message}") }
            }
        }
    }

    private fun promptManageChannels() {
        if (channels.isEmpty()) return
        val names = channels.map { "# ${it.name}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.manage_channels)
            .setItems(names) { _, index ->
                val channel = channels[index]
                MaterialAlertDialogBuilder(this)
                    .setTitle("删除 #${channel.name}？")
                    .setMessage("会同时删掉本机这个频道的聊天记录。relay 上的旧消息不会被删除。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        container.ioExecutor.execute {
                            container.messageStore.deleteChannel(channel.id)
                            main.post {
                                if (current?.id == channel.id) current = null
                                reloadChannels()
                            }
                        }
                    }
                    .show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun exportHistory() {
        container.ioExecutor.execute {
            val result = runCatching { container.exportService.exportHistory() }
            main.post {
                result.onSuccess { shareFile(it.file, "application/json") }
                    .onFailure { toast("导出失败：${it.message}") }
            }
        }
    }

    private fun exportSeeds() {
        container.ioExecutor.execute {
            val result = runCatching { container.exportService.exportSeeds() }
            main.post {
                result.onSuccess { shareFile(it.file, "application/json") }
                    .onFailure { toast("导出失败：${it.message}") }
            }
        }
    }

    private fun shareFile(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "分享 ${file.name}"))
    }

    private fun promptNickname() {
        val wrapper = TextInputLayout(this).apply { hint = "昵称（最多 24 字）"; setPadding(24, 8, 24, 0) }
        val edit = TextInputEditText(this).apply {
            setText(container.identity.nickname)
            setSelection(text?.length ?: 0)
        }
        wrapper.addView(edit)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.edit_nickname)
            .setMessage("公钥后缀不会变，所以改了昵称也认得出是你。")
            .setView(wrapper)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val name = edit.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) return@setPositiveButton
                container.identity.nickname = name
                attachNavHeader()
                toast("昵称已更新为 ${container.identity.uniqueName}")
            }
            .show()
    }

    private fun promptTheme() {
        val labels = arrayOf("跟随系统", "浅色", "深色")
        val mode = ThemePrefs.readMode(this)
        val checked = when (mode) {
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO -> 1
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES -> 2
            else -> 0
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.theme)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                val target = when (which) {
                    1 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                    2 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                    else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
                ThemePrefs.writeMode(this, target)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRelayStatus() {
        val urls = relayUrls()
        val statuses = relayManager.statuses()
        val lines = urls.map { url ->
            val probe = health[url]
            val live = statuses.firstOrNull { it.url == url }
            val mark = when {
                probe == null -> "… "
                probe.ok -> "✓ "
                else -> "✗ "
            }
            val head = "$mark$url"
            val parts = ArrayList<String>()
            if (probe == null) {
                parts.add("未检测")
            } else {
                parts.add(probe.label())
                parts.add("${probe.ms} ms")
                probe.detail?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            }
            live?.let { parts.add("连接：" + stateLabel(it.state)) }
            "$head\n    " + parts.joinToString(" · ")
        }.toTypedArray()

        val okCount = urls.count { health[it]?.ok == true }
        val tested = urls.count { health[it] != null }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (tested == 0) "节点体检（检测中…）" else "节点体检（$okCount/$tested 可用）")
            .setItems(lines) { _, which -> probeOne(urls[which]) }
            .setNeutralButton("全部重测") { _, _ -> probeRelays(force = true) }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showAbout() {
        val text = """
            xhzmsg v1.0.0 · 包名 $packageName
            事件公钥：${container.identity.pubkeyHex}

            这一版实到哪：
            · 频道消息走 Nostr relay（NIP-01），正文 AES-GCM 加密，密钥固定为 "xhzmsg_relay"
            · 频道用 tag 映射成 xhzmsg_<频道 id>；输入 id 即订阅：有就加入，没有就当它存在
            · 新设备打开会从 relay 往前翻页补齐历史（100 条/页、最多 5 页），不靠别人在线
            · 消息存三层：relay、本地 SQLite、exports/archive.jsonl（追加写，可导出）
            · 前台 90 秒一次 presence 心跳；后台每 15 分钟由 WorkManager 补一次同步
            · 运行时连通的节点会写进 /sdcard/Android/data/$packageName/files/seeds.json，可导出种子包

            这一版没做（接口在 sync/FutureWork.kt）：
            · 客户端之间直连同步（需要 NAT 穿透/中继，小圈子基本连不上）
            · 外部存档节点发现（公共免费可写存储基本不存在，也不该滥用别人的服务）
            · 节点经验互传（没有信任链时容易被投毒，先用手工种子包更稳）

            APK 自己在手机上改不了，所以「把新节点硬编码回包里」只能在下次构建时，
            用 tools/merge-seeds.py 把种子包并进 res/raw/default_relays.json。
        """.trimIndent()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.about)
            .setMessage(text)
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------------------------------------------------------- RelayManager 回调

    override fun onRelayStateChanged() {
        refreshRelayBar()
    }

    override fun onPeersChanged(count: Int) {
        refreshRelayBar()
    }

    override fun onMessagesArrived(channelId: String) {
        if (current?.id != channelId) return
        if (pendingReload) return
        pendingReload = true
        main.postDelayed({
            pendingReload = false
            current?.let { reloadMessages(it) }
        }, 400)
    }

    override fun onPublishResult(eventId: String, delivered: Int, lastError: String?) {
        if (delivered == 0) {
            toast("节点暂时都连不上，消息已存在本地，连上后会补发")
        }
        current?.let { channel ->
            main.postDelayed({ reloadMessages(channel) }, 600)
        }
    }

    private fun refreshRelayBar() {
        val total = relayManager.relayCount()
        val online = relayManager.connectedCount()
        val peers = relayManager.peerCount()
        val urls = container.relayConfig.mergedRelays().map { it.url }
        val tested = urls.mapNotNull { health[it] }
        val okCount = tested.count { it.ok }
        // 全部节点都失败、而且失败原因一模一样 —— 那基本是这台手机出网的问题，不是 12 个站同时死。
        val allFailedSame = urls.isNotEmpty() && tested.size == urls.size && okCount == 0 &&
            tested.map { it.kind }.distinct().size == 1

        relayText.text = when {
            probing && tested.isEmpty() -> "正在体检 ${urls.size} 个节点…"
            allFailedSame -> "疑似网络受限：${urls.size} 个节点全部${tested.first().label()}"
            tested.isEmpty() -> "$online/$total 节点在线 · 本地为主库"
            else -> "$online/$total 在线 · 体检 $okCount/${urls.size} 可用 · $peers 台设备"
        }
        val color = when {
            allFailedSame -> R.color.status_offline
            okCount > 0 || online > 0 -> R.color.status_online
            else -> R.color.status_offline
        }
        relayDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, color))
    }

    /**
     * 系统栏边距：android 15 起（部分厂商更早）会强制 edge-to-edge，
     * 光靠 xml 里的 fitsSystemWindows 不可靠，所以自己按 insets 留出状态栏、挖孔、导航栏和输入法高度。
     */
    private fun applyWindowInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night

        val header = navView.getHeaderView(0)
        val base = intArrayOf(header.paddingLeft, header.paddingTop, header.paddingRight, header.paddingBottom)
        ViewCompat.setOnApplyWindowInsetsListener(drawer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // 主内容：顶部让开状态栏/挖孔，底部让开导航栏或输入法（gesture 与三键都按实际高度算）。
            mainRoot.setPadding(0, bars.top, 0, maxOf(bars.bottom, ime.bottom))
            // 抽屉：header 的背景铺到状态栏底下，文字整体下移；菜单底部留出导航栏高度。
            header.setPadding(base[0], base[1] + bars.top, base[2], base[3])
            navView.setPadding(0, 0, 0, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(drawer)
    }

    private fun relayUrls(): List<String> = container.relayConfig.mergedRelays().map { it.url }

    private fun probeRelays(force: Boolean = false) {
        if (probing) return
        val now = System.currentTimeMillis()
        if (!force && now - lastProbeAt < 5 * 60_000L && health.isNotEmpty()) return
        probing = true
        lastProbeAt = now
        refreshRelayBar()
        val urls = relayUrls()
        container.ioExecutor.execute {
            val pool = Executors.newFixedThreadPool(4)
            val futures = urls.map { url ->
                pool.submit {
                    val result = runCatching { RelayProbe.probe(url) }.getOrNull()
                    if (result != null) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            health[url] = result
                            refreshRelayBar()
                        }
                    }
                }
            }
            futures.forEach { runCatching { it.get() } }
            pool.shutdown()
            runOnUiThread {
                probing = false
                if (!isFinishing && !isDestroyed) refreshRelayBar()
            }
        }
    }

    private fun probeOne(url: String) {
        toast("正在重测 $url")
        container.ioExecutor.execute {
            val result = runCatching { RelayProbe.probe(url) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result != null) health[url] = result
                refreshRelayBar()
                showRelayStatus()
            }
        }
    }

    private fun stateLabel(state: RelayClient.State): String = when (state) {
        RelayClient.State.CONNECTED -> "已连接"
        RelayClient.State.CONNECTING -> "连接中"
        RelayClient.State.FAILED -> "连接失败"
        else -> "未连接"
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val MENU_GROUP_CHANNEL = 1
        private const val MENU_GROUP_ACTION = 2
        private const val MENU_CHANNEL_BASE = 1000
        private const val MENU_SEPARATOR = 900
        private const val MENU_JOIN_CHANNEL = 901
        private const val MENU_MANAGE_CHANNELS = 902
        private const val MENU_EXPORT_HISTORY = 903
        private const val MENU_IMPORT_HISTORY = 904
        private const val MENU_EXPORT_SEEDS = 905
        private const val MENU_RELAY_STATUS = 906
        private const val MENU_NICKNAME = 907
        private const val MENU_THEME = 908
        private const val MENU_RECONNECT = 909
        private const val MENU_ABOUT = 910
        private const val MENU_EXPORT_ARCHIVE = 911
    }
}
