# xhzmsg

一个小圈子用的去中心化聊天客户端：没有自建服务器，消息走公共 Nostr relay，
频道用 `xhzmsg_<频道名>` 的 tag 区分，正文 AES-GCM 加密后再发。
界面走 Material 3 + Discord 式「侧边频道栏 + 消息流」，深浅色跟随系统也能手动锁。

| 项目 | 值 |
| --- | --- |
| 显示名称 | `xhzmsg` |
| 包名 / applicationId | `bck.xahz.app.demo.xhzmsg` |
| 版本 | 1.3.0 (versionCode 3) |
| minSdk / targetSdk / compileSdk | 24 / 34 / 34 |
| AGP / Gradle / Kotlin / JDK | 8.1.4 / 8.7 / 1.9.22 / 17 |

---

## 一、这一版实际做到了什么

### 1. 频道聊天（真实 Nostr relay，不是假协议）

- 协议是 NIP-01：客户端用 secp256k1 私钥给事件签名，relay 只负责转发和存。
- 每条消息是 `kind: 1` 事件，tag 为：

  ```json
  [["t", "xhzmsg_lobby"], ["client", "xhzmsg"]]
  ```

  频道 id 由频道名生成（ASCII 名直接用，中文名压成 `chXXXX` 这种稳定短 id），
  订阅时用 `{"kinds":[1], "#t":["xhzmsg_lobby"], "limit":100}`，
  新设备补齐历史时再带 `until` 往前翻页（100 条/页、最多 5 页、页间 900ms）
  —— relay 侧按 tag 过滤，不会把别人的内容推下来。
- 支持 NIP-42：遇到 `["AUTH", challenge]` 会用身份私钥签一个 `kind: 22242` 的事件回过去，
  否则不少 relay 会直接拒收。

### 2. 身份：不会忘，也尽量不撞

首次启动生成一对 secp256k1 密钥，公钥即 ID，落在 SharedPreferences
（`/data/data/bck.xahz.app.demo.xhzmsg/shared_prefs/xhzmsg_identity.xml`），
重启、升级、换深浅色都不会变。

- 展示名固定为 **`昵称·公钥后 4 位`**，例如 `小赫4821·7f3a`。
- 昵称可以在菜单里改，后缀不可能改（它是公钥的切片），所以同名也能一眼分开。
- 收到消息时，界面上显示的后缀 **取自事件的签名公钥**，不采信正文里自称的后缀 ——
  冒充者的后缀一定对不上，这是「至少让冒充可被识别」的落点。

### 3. 加密：可逆，但不是「真保密」

- AES-256-GCM，每条消息随机 12 字节 IV，输出 `xhz1:` + Base64(iv‖密文)。
- 密钥由固定口令 `xhzmsg_relay` 经 SHA-256 派生（按需求写死）。

必须说清楚：口令写死在客户端里，任何人拿到 APK 都能解开。
它挡的是 relay 的全文索引、搜索引擎、以及顺手翻数据库的人，不是有心人。
要真正私密，得换成 NIP-44 或每对会话一次性密钥，这一版没做。

### 4. 多 relay：fan-out 发、合并去重收、克制重连

节点列表三层合并、去重、按顺序：

1. `res/raw/default_relays.json`（编译进 APK 的默认值）
2. `/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/relays.json`（你可以自己加，首次启动自动生成模板）
3. SQLite `seeds` 表（运行中真的连通过、被记下来的节点）

发送时 fan-out 到全部节点；接收时按事件 id 去重、按时间排序落库。
断线重连用指数退避（2s 起、60s 封顶）；断线期间最多积压 100 条，
连上后补发一次，不做「定时无脑重发」—— 公共 relay 是别人义务运维的，
刷屏式重发只会让自己的事件被整段丢弃。

### 5. 本地库是主库，relay 只是通道，另外还有一份可带走的存档

- 每条消息先落 SQLite（`messages` 表，主键就是事件 id，天然去重），界面只读本地库。
- 菜单 →「导出历史」生成完整 JSON 快照，「导入历史」把快照并回本地库（按 id 去重，
  缺的频道会自动建）。导出后可以直接用系统分享发给另一台设备，这就是「设备间共享」在
  第一版里的落地方式：不依赖 relay，也不依赖两台设备同时在线。

### 6. 种子文件与「自我更新」

运行期 app 没法改写自己的 APK，所以「把收集到的节点硬编码回包里」拆成三步：

1. 运行时：能连通的 relay 记进 SQLite，并写进
   `/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/seeds.json`；
2. 菜单 →「导出种子包」得到一个 `xhzmsg-seeds-*.json`，可以发给别人，也可以自己留着；
3. 下次构建前在电脑上跑：

   ```bash
   python3 tools/merge-seeds.py xhzmsg-seeds-1750000000.json
   ```

   它会把新节点并进 `app/src/main/res/raw/default_relays.json`，重新构建后就真的常驻进 APK 了。

这一步只能发生在构建机上 —— 这是安卓的限制，不是偷懒。

### 7. UI

- Material 3（`Theme.Material3.DayNight.NoActionBar`），Drawer 里是频道列表 + 功能菜单，
  右侧是消息流 + 输入栏 + 顶部节点状态条。
- 消息做成圆角气泡 + 首字头像 + 按公钥哈希取色的昵称，自己的消息底色不同并显示「我」。
- 深浅色三态：跟随系统 / 浅色 / 深色（菜单 →「深浅色」），选择持久化。

---

## 二、目录结构

```
xhzmsg/
├── app/src/main/java/bck/xahz/app/demo/xhzmsg/
│   ├── XhzApp.kt                  Application + 深浅色初始化
│   ├── AppContainer.kt            手工依赖容器（不用 Hilt，省掉注解处理器）
│   ├── ThemePrefs.kt              深浅色持久化
│   ├── crypto/
│   │   ├── Secp256k1.kt           secp256k1 + BIP-340 Schnorr 签名/验签（纯 Kotlin）
│   │   ├── MessageCipher.kt       AES-GCM 加解密
│   │   ├── Base64Codec.kt         自己的 Base64（为了能在 JVM 单测里跑）
│   │   └── Hex.kt
│   ├── nostr/
│   │   ├── NostrEvent.kt          NIP-01 事件、规范序列化、id 计算
│   │   ├── MessageCodec.kt        载荷格式 + 频道 tag 映射
│   │   ├── RelayClient.kt         单个 relay 的 WebSocket（NIP-01/42、退避重连）
│   │   └── RelayManager.kt        多节点调度、去重、落库
│   ├── data/
│   │   ├── IdentityStore.kt       身份与昵称
│   │   ├── MessageStore.kt        SQLite：channels / messages / seeds
│   │   ├── RelayConfig.kt         三层节点列表、relays.json、seeds.json
│   │   └── ExportService.kt       历史导出/导入、种子包导出
│   ├── sync/FutureWork.kt         未实现三项的接口契约（见下）
│   └── ui/
│       ├── MainActivity.kt        抽屉、频道、发送、菜单
│       └── MessageAdapter.kt      消息列表
├── app/src/test/java/.../CryptoTest.kt   7 个 JVM 单元测试
├── app/src/main/res/raw/default_relays.json
├── tools/merge-seeds.py
└── README.md
```

---

## 三、怎么构建

### 方式 A：AndroidIDE（你的主力路线）

1. 解压源码，AndroidIDE → Open Project 选 `xhzmsg` 目录。
2. 工具链要求：**JDK 17**、Gradle **8.7**、AGP 8.1.4（项目里已经写死，不用改）。
   AndroidIDE 2.7.x 自带的工具链正好是这一代；如果你的 AndroidIDE 版本更老、
   只支持 Gradle 8.5 以下，把 `gradle/wrapper/gradle-wrapper.properties` 里
   `distributionUrl` 的版本号改成它支持的版本（AGP 8.1.4 最低要 Gradle 8.0）。
3. 直接 Build → 产物在 `app/build/outputs/apk/debug/app-debug.apk`。

国内下载 Gradle 慢的话，把 wrapper 的地址换成腾讯镜像（本次构建用的就是它）：

```properties
distributionUrl=https\://mirrors.cloud.tencent.com/gradle/gradle-8.7-bin.zip
```

### 方式 B：命令行

```bash
# 需要 JDK 17 + Android SDK（platforms;android-34、build-tools;34.0.0）
echo "sdk.dir=/你的/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest     # 7 个加密/协议单元测试
```

`local.properties` 故意没有打进压缩包 —— 它要指向你自己机器上的 SDK。

### 已构建产物

`xhzmsg-v1.3.0-debug.apk`（约 6.5 MB，debug 签名，可直接安装）。
它是这次交付里用 Gradle 8.7 + JDK 17 + SDK 34 实际构建出来的，不是占位文件。

---

## 四、装到手机后会发生什么

```
/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/
├── relays.json                    首次启动生成，可以自己加节点（改完重启 app 生效）
├── seeds.json                     运行中写：连通过的节点
└── exports/                       导出历史、导出种子包都落在这里
    ├── xhzmsg-history-<时间戳>.json
    └── xhzmsg-seeds-<时间戳>.json
```

身份和昵称在 `/data/data/.../shared_prefs/xhzmsg_identity.xml`，
卸载 app 就等于丢身份（别人再看到的是新公钥）。要留身份就导出历史，
但**私钥不会进导出文件**，这是有意的：导出文件会被到处传。

---

## 五、默认 relay 列表，以及「为什么我也不确定它们还活着」

这次构建所在的沙盒出网被限制：**对任何公共 relay 的 WebSocket 握手都连不通**
（damus / nos.lol / nostr.band 等全部超时或被拦）。所以下面这 12 个节点来自社区长期在用的
公共列表，按「无需认证即可读写」挑选，**不是我在这里逐个握手验证通过的结果**：

1. `wss://relay.damus.io`
2. `wss://nos.lol`
3. `wss://relay.primal.net`
4. `wss://relay.nostr.band`
5. `wss://nostr.mom`
6. `wss://relay.nostr.bg`
7. `wss://offchain.pub`
8. `wss://relay.snort.social`
9. `wss://nostr-pub.wellorder.net`
10. `wss://relay.froth.zone`
11. `wss://relay.orangepill.dev`
12. `wss://nostr.bitcoiner.social`

公共节点会关停、会改策略、会限流，这不是客户端能解决的。能回答「现在到底能不能用」的
是 app 里的节点体检（第十一节）：它给每个节点分类失败原因，并在**全部节点同时失败、
而且原因一模一样**时，直接告诉你「疑似网络受限」——那多半是手机出网的问题，不是 12 个站同时死。
真连不上就在 `relays.json` 里换掉，或者按第十二节自己搭一个。

## 六、明确没做的三项（以及为什么）

接口都写在 `app/src/main/java/bck/xahz/app/demo/xhzmsg/sync/FutureWork.kt`：

1. **客户端之间直连同步（`PeerSync`）**
   需要公网可达端口或 NAT 穿透/STUN/TURN。小圈子里几乎没有设备有稳定入口，
   做出来大概率是「永远连不上」的代码，最后还是要一台服务器 —— 而你要的正是「没有服务器」。
2. **外部存档节点（`ArchiveStore`）**
   匿名、免费、长期可写、还不怕别人滥用的公共存储基本不存在。
   往别人的免费接口里灌聊天记录属于明确的滥用，所以不做。
3. **节点经验互传（`RelayGossip`）**
   没有签名信任链时，节点列表可以被投毒（塞一堆假节点让你连不上）。
   第一版用「种子文件 + 手工并入」这种单向、可审阅的方式更稳。

另外两点现实限制，一并写清楚：

- **APK 不能在运行时改自己**：所以「自我更新」= 种子文件 + 导出 + 构建时合并（见 1.6）。
- **后台不是常驻服务**：前台时 WebSocket 常连；退到后台由 WorkManager 每 15 分钟唤醒一次
  （系统允许的最小周期），连最多 4 个节点收一轮增量就断开。没有申请前台服务，所以不会常驻耗电，
  但也不是「秒收」——后台时最长可能晚 15 分钟。

---

## 七、已知限制

- 只有文字消息，没有图片、表情包、私聊、已读、@。
- 界面一次最多显示 400 条（`MessageStore.messages(limit)`）；从 relay 补齐时每个节点每频道最多往前翻 5 页（500 条）。
- 未发出的消息只存在内存 outbox 里：进程被杀会丢「待发」，但本地记录还在（显示「发送中」）。
- 频道 slug 走 ASCII 规则，中文频道名会变成 `chXXXX`；同名中文频道在不同设备上
  hash 一致，所以仍然能互通。
- relay 的事件大小限制、频率限制没有做自适应，被限流时只会表现为发送失败。
- 公开 relay 上的明文历史：别人只要知道你的 `xhzmsg_` tag，就能拉到密文；
  解不解得开取决于他们有没有你的 APK（有就能解，见 1.3）。

---

## 八、测试

`app/src/test/java/bck/xahz/app/demo/xhzmsg/CryptoTest.kt`（JVM 单测，`./gradlew test` 全绿）：

| 用例 | 校验点 |
| --- | --- |
| `bip340OfficialVector0` | BIP-340 官方向量 0：公钥与签名逐字节一致 |
| `bip340MoreVectors` | 另外两组向量（含高位标量）签名一致 + 验签通过 |
| `verifyRejectsTamperedMessage` | 篡改消息后验签必须失败 |
| `eventIdMatchesReferenceClient` | 事件 id 与参考实现（noble/secp256k1）算出的 SHA-256 一致 |
| `eventSignsAndVerifies` | 事件签名、`toJson()`、id/pubkey/sig 三者自洽 |
| `cipherRoundTrip` | AES-GCM 往返、随机 IV、明文不误判 |
| `base64RoundTrip` | 自写 Base64 与 `java.util.Base64` 结果一致 |


---

## 九、v1.1：两个场景的结论，以及为此改了什么

先给结论，再说为什么 —— 结论是对着代码读出来的，不是猜的。

### 场景一：A 发完消息后，B 才装好上线，两台同时在线

**能收到。**

原因：B 是全新设备，本地库空 → `store.latestTimestamp(channel)` 返回 0 →
REQ 不带 `since`，relay 按 tag 返回最新的一批事件（v1.0 是 300 条，v1.1 改成翻页取）。
relay 是存储转发模型，A 发的事件只要还在 relay 手里，B 一连上就会拿到。

**但 v1.0 有两个坑**，都是这次修掉的：

1. 只取最新 300 条，频道聊得久了，旧消息会落到 300 条之外 —— 补不回来；
2. 只翻一页就停，没有任何 `until` 回溯。

v1.1 改成：频道本地不足 100 条时，自动按 `until` 往前翻页（每页 100、最多 5 页、页间停 900ms），
所以新设备打开时会尽量把历史捞全；同一个频道 5 分钟内只补一次，不会反复刷 relay。

### 场景二：后来只有 B 在线（A 早就关了）

**同样能收到，而且不依赖 A 在线。**

这点很关键：Nostr 里消息不属于某台设备，属于 relay。A 发完就可以关机，
B 上线时是直接向 relay 要 `xhzmsg_<频道>` 的历史，跟 A 在不在没关系。

**真正的风险不是「A 不在线」，而是「relay 不存了」。** 公共 relay 常有保留策略
（按天数清、按每频道条数清、或者干脆关停），一旦清掉，B 就再也拿不到 ——
这跟客户端写得好不好无关。所以「让消息存得尽量久」只能靠多层兜底：

| 层 | 存在哪 | 谁能拿到 | 能存多久 |
| --- | --- | --- | --- |
| 1. relay | 公共节点 | 任何知道频道 tag 的人 | 看节点心情，可能几天到几周 |
| 2. 本地库 | SQLite `messages` | 本机 | 不主动删就一直有 |
| 3. 存档文件 | `exports/archive.jsonl`（追加写、一行一条） | 拷贝文件的人 | 只要文件在 |
| 4. 导出快照 | 菜单「导出历史」的 JSON | 分享给谁谁有 | 同上 |

第 3 层是 v1.1 新加的：每条新消息落库的同时追加进 `archive.jsonl`，不重写、不压缩，
坏一行不影响其它行。卸载 app 前把 `Android/data/bck.xahz.app.demo.xhzmsg/files/exports/`
整个拷走，历史就还在；换设备时用「导入历史」并回去。

### 顺带做的三件事

1. **lobby 是硬性默认频道**：每次启动都检查，被删也会补回来。其它频道不再预置 ——
   现在「输入 id 就加入」，预置频道反而会让人以为要先创建。
2. **加入频道 = 输入 id**：菜单「加入频道」→ 输入 `night` → 直接订阅 `xhzmsg_night`。
   本地没有就建一条本地记录（名字就是你输的），有就切过去。没有「创建」「申请」「审核」这些步骤，
   因为频道本来就只是 relay 上的一个 tag。输中文会按 hash 压成 `chXXXX`，不同设备算出来一样，照样互通。
3. **在线探测**：前台每 90 秒发一次 presence 心跳（kind 20001，ephemeral，relay 不落库），
   状态条显示「N 台设备」；发现对端比自己新就立刻补一轮增量订阅。
   心跳只用于「看得见谁在线 + 触发补同步」，**不搬消息** —— 消息始终走 relay，
   客户端之间直连仍然没做（原因见第六节）。

### 两个场景的最终行为（v1.1）

- B 首次打开：立刻对每个频道做「无 since + 翻页」的补齐，最多回溯 5 页/节点；
  同时 WorkManager 已排好 15 分钟一次的增量同步。
- B 之后每次打开：带 `since = 本地最新 - 30 秒` 的增量 REQ，靠事件 id 去重，不重复存。
- 后台 15 分钟内别人说的话：下一次唤醒补回来（前提仍是 relay 还留着）。
- A 离线、relay 也清了：只有 A 本机的库和 `archive.jsonl` 还有；
  B 想要就只能靠导出文件，这是 relay 模型的硬边界，客户端绕不过去。


## 十、v1.2：侧栏被状态栏压住的修复

**症状**：抽屉顶部那块（头像 + 昵称的公钥条）被状态栏挡掉上半截。

**原因**：布局里 `DrawerLayout` 和 `NavigationView` 都写了 `android:fitsSystemWindows="true"`。
两个都想自己吃 inset，结果是 `DrawerLayout` 先把 inset 消费掉、`NavigationView` 拿到 0，
于是抽屉内容顶到屏幕最上面。Android 15（以及 HyperOS 这类厂商实现）会强制 edge-to-edge，
这时候这个属性基本不生效，问题就变成必然。

**修法**（不再依赖 `fitsSystemWindows`，也不写死任何 dp）：

- `WindowCompat.setDecorFitsSystemWindows(window, false)`，自己接管 inset；
- 一个 `ViewCompat.setOnApplyWindowInsetsListener` 同时处理主内容与抽屉：
  - 主内容：`top = 状态栏 + 挖孔`，`bottom = max(导航栏, 输入法)`；
  - 抽屉 header：`paddingTop += 状态栏高度`，让 header 的背景一直铺到状态栏底下，文字整体下移；
  - 抽屉列表：底部 padding = 导航栏高度，最后一项不会被手势条压住；
- 状态栏/导航栏透明，图标明暗跟深浅色走（`isAppearanceLightStatusBars` 等）；
- 全部用实际 insets 算，所以手势导航、三键导航、横屏挖孔、弹出键盘都会自动对上。

## 十一、节点体检：分清「节点挂了」和「手机出网有问题」

启动时用 4 个线程并发探全部 12 个节点，三关依次过，哪关挂就报哪一类：

| 关卡 | 做什么 | 失败归类 |
| --- | --- | --- |
| 1 | DNS 解析域名 | 域名解析失败 |
| 2 | TCP 连接 + TLS 握手（带 SNI） | TLS 握手失败 / 连接超时 |
| 3 | WebSocket 握手 + 一条 `{"kinds":[0],"limit":1}` 的最小 REQ | HTTP 或 WebSocket 拒绝 / 需要认证 |

每个节点都记耗时（毫秒）。展示位置：

- **状态条**：`x/12 在线 · 体检 y/12 可用 · N 台设备`；
  如果 12 个全部失败且归类一致，直接显示
  **「疑似网络受限：12 个节点全部TLS 握手失败」**（举例），而不是让你以为节点全死了。
- **菜单 →「节点状态」**：每行一个节点，显示 ✓/✗、分类原因、耗时、以及当前连接状态；
  **点任意一行就单独重测那个节点**，底下还有「全部重测」。

克制的地方：体检只发一条 limit 1 的 REQ，不订阅、不写数据；全量体检 5 分钟内不重复做，
避免反复重连时拿 12 个公共节点当靶子。

## 十二、可选：用 Cloudflare Workers 自建一个 relay

公共节点随时会挂、会清历史。想稳一点，可以拿 Cloudflare Workers 免费额度搭一个自己的 relay，
把它当「主节点」写进 `relays.json`，剩下的公共节点只当备份。

做法（Workers + Durable Objects 这一套，社区有现成实现，常被叫 `cfrelay` / workers-nostr 之类；
**具体仓库名和配置项以那个项目自己的 README 为准**——我在这个沙盒里没法验证它们的当前状态）：

1. 注册 Cloudflare 账号（免费计划够用），电脑上装 Node，`npm i -g wrangler`，`wrangler login`；
2. 取一个 Workers 版 relay 项目，按它的说明在 `wrangler.toml` 里配 Durable Object 绑定与 migration；
3. `wrangler deploy`，拿到 `wss://<worker名>.<你的账号>.workers.dev`；
4. 想地址好看就绑自定义域名（CNAME 到 workers.dev）；
5. 把地址写进 `/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/relays.json`，
   或者用 `tools/merge-seeds.py` 并进默认列表，下次构建就常驻；
6. 回 app 里「节点状态」点它重测，显示「可用」就成了。

**能带来什么**：历史留多久你说了算（公共节点通常按天数或条数清）；不再赌 12 个公共节点的存活；
小圈子可以只在 `relays.json` 里留自己这一个节点，谁也别想蹭。
**代价**：Workers 免费档每天 10 万请求、Durable Object 存储单独计费，超了会被限流；
一台 relay 没有冗余，它挂了消息就只剩本地库和 `archive.jsonl`。
**安全性没变**：正文还是那把固定口令派生的 AES 密钥，relay 上存的是密文，但拿到 APK 的人能解。
