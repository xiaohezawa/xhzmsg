# xhzmsg

小圈子用的去中心化聊天客户端。没有自建服务器，消息走公共 Nostr relay，频道用 `xhzmsg_<频道名>` 的 tag 区分，正文 AES-GCM 加密后再发。界面是 Material 3 的「侧边频道栏 + 消息流」，深浅色跟随系统也可手动锁定。

| 项目 | 值 |
| --- | --- |
| 包名 / applicationId | `bck.xahz.app.demo.xhzmsg` |
| 版本 | 1.3.0 (versionCode 3) |
| minSdk | 24（Android 7.0） |

## 功能

### 频道聊天

- 协议 NIP-01：客户端用 secp256k1 私钥给事件签名，relay 只负责转发和存储。
- 每条消息是 `kind: 1` 事件，tag 为 `[["t","xhzmsg_lobby"],["client","xhzmsg"]]`；订阅时用 `{"kinds":[1],"#t":["xhzmsg_lobby"],"limit":100}`。
- 支持 NIP-42：收到 `["AUTH", challenge]` 会用身份私钥签一个 `kind: 22242` 的事件回过去，否则不少 relay 直接拒收。
- `lobby` 是固定频道，每次启动都检查，被删也会补回来。
- 加入频道 = 菜单「加入频道」输入 id，例如 `night` 就订阅 `xhzmsg_night`，没有创建、审核这些步骤。中文频道名会压成 `chXXXX`，不同设备算出的 id 一致，照样互通。

### 身份

- 首次启动生成一对 secp256k1 密钥，公钥即 ID，存在 `shared_prefs/xhzmsg_identity.xml`，重启、升级都不会变。
- 显示名固定为 `昵称·公钥后 4 位`，例如 `小赫4821·7f3a`。昵称可在菜单里改，后缀不可能改。
- 界面显示的后缀取自事件的签名公钥，不采信正文里自称的后缀，冒名者的后缀一定对不上。

### 加密

- AES-256-GCM，每条消息随机 12 字节 IV，输出 `xhz1:` + Base64(iv‖密文)。
- 密钥由内置固定口令经 SHA-256 派生。口令写在客户端里，拿到 APK 的人都能解开：它挡的是 relay 全文索引、搜索引擎和顺手翻数据库的人，不是有心人。

### 多节点

节点列表三层合并、去重、按顺序：

1. `res/raw/default_relays.json`（编译进 APK 的默认值）
2. `/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/relays.json`（自己加节点写这里，改完重启 app 生效）
3. SQLite `seeds` 表（运行中真的连通过的节点）

发送时 fan-out 到全部节点；接收按事件 id 去重、按时间排序落库。断线重连用指数退避（2s 起、60s 封顶）。

### 本地库与存档

- 每条消息先落 SQLite（`messages` 表，主键是事件 id，天然去重），界面只读本地库。
- 菜单 →「导出历史 / 导入历史」生成并合并完整 JSON 快照，按 id 去重、缺的频道自动建，导出后可直接用系统分享发给另一台设备。
- 新消息同时追加进 `exports/archive.jsonl`，一行一条，坏一行不影响其它行。

### 节点体检

启动时并发探测全部节点，三关依次过：DNS 解析 → TCP 连接与 TLS 握手 → WebSocket 握手加一条最小 REQ，哪关挂就报哪一类原因并记耗时。「节点状态」里点任意一行可单独重测该节点。若全部节点同时失败且原因一模一样，直接提示「疑似网络受限」，说明多半是本机出网的问题。

## 数据目录

```
/sdcard/Android/data/bck.xahz.app.demo.xhzmsg/files/
├── relays.json                     首次启动生成，可自行增删节点
├── seeds.json                      运行期写入：连通过的节点
└── exports/
    ├── xhzmsg-history-<时间戳>.json
    ├── xhzmsg-seeds-<时间戳>.json
    └── archive.jsonl
```

身份和昵称在 `/data/data/bck.xahz.app.demo.xhzmsg/shared_prefs/xhzmsg_identity.xml`，卸载 app 就等于丢身份。要换机就先把 `exports/` 整个拷走；私钥不会进导出文件，这是有意的，因为导出文件会被到处传。

## 构建

```bash
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```

需要 JDK 17 与 Android SDK（platforms;android-34、build-tools;34.0.0）。产物在 `app/build/outputs/apk/debug/app-debug.apk`，单测用 `./gradlew :app:testDebugUnitTest`。

## 已知限制

- 只有文字消息，没有图片、表情包、私聊、已读、@。
- 界面一次最多显示 400 条；从 relay 补齐时每个节点每频道最多回溯 5 页（500 条）。
- 未发出的消息只在内存里，进程被杀会丢掉「待发」。
- 退到后台由 WorkManager 每 15 分钟唤醒一次收一轮增量，最长可能晚 15 分钟；没有常驻前台服务。
- 公共 relay 会关停、限流、按天数或条数清历史，消息能留多久取决于节点策略，客户端绕不过去。
- APK 运行期无法改写自身，想让节点列表常驻进包，得在构建前用 `tools/merge-seeds.py` 把种子包并进 `default_relays.json`。
- 公共节点连不上时，可在 `relays.json` 里换成自建节点；用 Cloudflare Workers 免费额度就能搭一个 relay（社区有 workers-nostr 这类现成实现，按它自己的 README 配）。