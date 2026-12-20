package bck.xahz.app.demo.xhzmsg.nostr

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * 节点体检：把「连不上」拆成能看懂的原因，分清是节点挂了还是手机出网有问题。
 *
 * 三关依次过，哪一关挂就报哪一类：
 *  1. DNS 解析        → 域名解析失败
 *  2. TCP + TLS 握手  → TLS 握手失败 / 连接超时
 *  3. WebSocket 握手 + 一次最小 REQ → HTTP 或 WebSocket 拒绝 / 需要认证 / 可用
 *
 * 体检只发一条 `{"kinds":[0],"limit":1}` 的 REQ，不订阅、不写数据，对公共节点很轻。
 */
object RelayProbe {

    enum class Kind { OK, DNS, TLS, TIMEOUT, REJECTED, AUTH, OTHER }

    data class Result(
        val url: String,
        val kind: Kind,
        val detail: String?,
        val ms: Long
    ) {
        val ok: Boolean get() = kind == Kind.OK

        fun label(): String = when (kind) {
            Kind.OK -> "可用"
            Kind.DNS -> "域名解析失败"
            Kind.TLS -> "TLS 握手失败"
            Kind.TIMEOUT -> "连接超时"
            Kind.REJECTED -> "HTTP/WebSocket 拒绝"
            Kind.AUTH -> "需要认证"
            Kind.OTHER -> "其它错误"
        }
    }

    private const val CONNECT_TIMEOUT_MS = 5000
    private const val WS_TIMEOUT_MS = 9000

    fun probe(url: String): Result {
        val start = System.currentTimeMillis()
        fun done(kind: Kind, detail: String?) =
            Result(url, kind, detail?.take(90), System.currentTimeMillis() - start)

        val uri = runCatching { URI(url) }.getOrNull() ?: return done(Kind.OTHER, "URL 不合法")
        val host = uri.host ?: return done(Kind.OTHER, "URL 缺少主机名")
        val port = if (uri.port > 0) uri.port else 443

        // 第一关：DNS
        try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            return done(Kind.DNS, e.message ?: "UnknownHost")
        }

        // 第二关：TCP + TLS
        try {
            val context = SSLContext.getInstance("TLS")
            context.init(null, null, null)
            val socket = context.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = CONNECT_TIMEOUT_MS
            runCatching {
                val params = socket.sslParameters
                params.serverNames = listOf(SNIHostName(host))
                socket.sslParameters = params
            }
            socket.startHandshake()
            socket.close()
        } catch (e: SocketTimeoutException) {
            return done(Kind.TIMEOUT, "TCP/TLS 超时")
        } catch (e: SSLException) {
            return done(Kind.TLS, e.message)
        } catch (e: Exception) {
            val message = e.message.orEmpty()
            return if (message.contains("timeout", true)) done(Kind.TIMEOUT, message)
            else done(Kind.OTHER, message.ifBlank { e.javaClass.simpleName })
        }

        // 第三关：WebSocket 握手 + 一次最小 REQ
        val latch = CountDownLatch(1)
        val verdict = AtomicReference<Result?>(null)
        val client = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""["REQ","probe",{"kinds":[0],"limit":1}]""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val array = runCatching { JSONArray(text) }.getOrNull() ?: return
                when (array.optString(0, "")) {
                    "EVENT", "EOSE", "OK", "NOTICE" -> {
                        verdict.compareAndSet(null, done(Kind.OK, null))
                        latch.countDown()
                    }
                    "AUTH" -> {
                        verdict.compareAndSet(null, done(Kind.AUTH, "relay 要求 NIP-42 认证"))
                        latch.countDown()
                    }
                    "CLOSED" -> {
                        val reason = array.optString(2, "")
                        val kind = if (reason.contains("auth", true)) Kind.AUTH else Kind.REJECTED
                        verdict.compareAndSet(null, done(kind, "CLOSED: $reason"))
                        latch.countDown()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                val kind = when {
                    code == 401 || code == 403 -> Kind.AUTH
                    code != null && code >= 400 -> Kind.REJECTED
                    t is SocketTimeoutException -> Kind.TIMEOUT
                    t is SSLException || t.cause is SSLException -> Kind.TLS
                    t.message?.contains("timeout", true) == true -> Kind.TIMEOUT
                    else -> Kind.OTHER
                }
                val prefix = if (code != null) "HTTP $code " else ""
                verdict.compareAndSet(
                    null,
                    done(kind, prefix + (t.message ?: t.javaClass.simpleName))
                )
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                verdict.compareAndSet(null, done(Kind.REJECTED, "连接被关闭($code) $reason"))
                latch.countDown()
            }
        }

        val socket = client.newWebSocket(Request.Builder().url(url).build(), listener)
        val finished = runCatching { latch.await(WS_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        runCatching { socket.close(1000, "probe") }
        runCatching {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
        if (!finished) return done(Kind.TIMEOUT, "WebSocket 无响应")
        val result = verdict.get() ?: done(Kind.TIMEOUT, "无响应")
        return result.copy(ms = System.currentTimeMillis() - start)
    }
}
