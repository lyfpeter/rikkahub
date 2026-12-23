package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.remote.LyfclawApiError
import me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * lyfclaw `/ws` mux 客户端（voice-live-full-duplex P3：委托控制面）。
 *
 * 一条 WebSocket 承载多条逻辑流（帧协议见后端 `docs/ws-protocol.md`）::
 *
 *     上行 {"type":"open","streamId","endpoint","payload"} / {"type":"data","streamId","data"}
 *          / {"type":"cancel","streamId"} / {"type":"pong"}
 *     下行 {"type":"ready"} / {"type":"opened","streamId"} / {"type":"item","streamId","value"}
 *          / {"type":"error","streamId","error{code,message}} / {"type":"end","streamId"} / {"type":"ping"}
 *
 * 用户面鉴权：先 `POST /api/tenant/ws-ticket` 取短命票据（TTL ≤300s），再连
 * `wss://<base>/ws?ticket=…&scope=user`。票据是连接级一次性握手，断线重连要重取。
 *
 * 本类只做**传输 + 帧编解码 + 流分发**；业务语义（voice_delegate 委托协议）在
 * [LiveVoiceDelegateBridge]。
 */
class LyfclawWsClient(
    private val okHttpClient: OkHttpClient,
    /** 取 baseUrl/token（与 [me.rerere.rikkahub.service.LyfclawChatService.requireContext] 同源）。 */
    private val requireContext: () -> Pair<String, String>,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val streamIdSeq = AtomicLong(0)
    private var webSocket: WebSocket? = null

    /** streamId → 该流的 item 消费者（open 注册、终结帧移除）。 */
    private val itemHandlers = ConcurrentHashMap<String, (JsonObject) -> Unit>()

    /** streamId → open 的应答（opened=Unit；error=异常）。 */
    private val openWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /** 连接级错误（onFailure / 关闭码 4401/4403/1013）——通知所有在途流。 */
    @Volatile
    private var connectionError: String? = null

    val connected: Boolean get() = webSocket != null && connectionError == null

    /**
     * 建立连接并等 `ready` 帧。
     *
     * @throws IllegalStateException 未登录；
     * @throws LyfclawApiError 取票失败 / 握手被拒（关闭码语义见 protocol 的 CLOSE_*）。
     */
    suspend fun connect(timeoutMs: Long = 15_000L) {
        if (connected) return
        withContext(Dispatchers.IO) {
            val (baseUrl, token) = requireContext()
            val ticket = fetchWsTicket(baseUrl, token)
            val wsUrl = buildWsUrl(baseUrl, ticket)
            val ready = CompletableDeferred<Unit>()
            // 服务端 /ws 握手要求 Origin == Host（浏览器语义）；OkHttp 原生 WS 默认不带 Origin，
            // 没有就会 4403 missing origin。这里按连接目标补一个同源 Origin。
            val ws = okHttpClient.newWebSocket(
                Request.Builder()
                    .url(wsUrl)
                    .header("Origin", originFor(baseUrl))
                    .build(),
                Listener(ready),
            )
            webSocket = ws
            try {
                withTimeout(timeoutMs) { ready.await() }
            } catch (t: Throwable) {
                ws.cancel()
                if (webSocket === ws) webSocket = null
                throw t
            }
        }
    }

    /** 断开并清空在途流（各 waiter 以异常收尾）。 */
    fun disconnect() {
        webSocket?.close(1000, "client shutdown")
        webSocket = null
        failAllWaiting("connection closed")
        itemHandlers.clear()
        connectionError = null
    }

    /**
     * 开一条逻辑流。`onItem` 收流上所有 item 帧（含终结前的业务事件）；
     * error/end 终结后自动注销 handler。
     *
     * @throws IllegalStateException 未连接 / 流级 open 被拒（error 帧：越权 /
     *   会话归属门 fail-closed）。
     */
    suspend fun openStream(
        endpoint: String,
        payload: JsonObject = buildJsonObject { },
        onItem: (JsonObject) -> Unit,
    ): String {
        val ws = webSocket ?: throw IllegalStateException("WS not connected")
        val streamId = "s-${streamIdSeq.incrementAndGet()}"
        val opened = CompletableDeferred<Unit>()
        openWaiters[streamId] = opened
        try {
            val frame = buildJsonObject {
                put("type", "open")
                put("streamId", streamId)
                put("endpoint", endpoint)
                put("payload", payload)
            }
            if (!ws.send(frame.toString())) {
                throw IllegalStateException("WS send failed (closing)")
            }
            withTimeout(15_000L) { opened.await() }
        } finally {
            openWaiters.remove(streamId)
        }
        itemHandlers[streamId] = onItem
        return streamId
    }

    /** 流上发一条 data 帧（UTF-8 文本载荷）。 */
    fun sendData(streamId: String, data: String) {
        val ws = webSocket ?: throw IllegalStateException("WS not connected")
        val frame = buildJsonObject {
            put("type", "data")
            put("streamId", streamId)
            put("data", data)
        }
        if (!ws.send(frame.toString())) throw IllegalStateException("WS send failed (closing)")
    }

    /** 终结一条流（服务端不再回帧；语义「立即静默」）。 */
    fun cancelStream(streamId: String) {
        itemHandlers.remove(streamId)
        val ws = webSocket ?: return
        val frame = buildJsonObject {
            put("type", "cancel")
            put("streamId", streamId)
        }
        ws.send(frame.toString())
    }

    private fun failAllWaiting(reason: String) {
        val exc = IllegalStateException(reason)
        openWaiters.values.forEach { it.completeExceptionally(exc) }
        openWaiters.clear()
    }

    // ── 服务端帧分发 ─────────────────────────────────────────────────────

    private inner class Listener(
        private val ready: CompletableDeferred<Unit>,
    ) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = Unit

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { json.parseToJsonElement(text).jsonObject }
                .getOrElse { return } // 畸形帧：丢弃（服务端负责合法性，这里防御）
            when (frame.str("type")) {
                "ready" -> ready.complete(Unit)
                "ping" -> webSocket.send("""{"type":"pong"}""")
                "opened" -> openWaiters[frame.str("streamId")]?.complete(Unit)
                "item" -> {
                    val sid = frame.str("streamId")
                    val value = frame["value"]?.jsonObject ?: return
                    itemHandlers[sid]?.invoke(value)
                }
                "error" -> {
                    val sid = frame.str("streamId")
                    val err = frame["error"]?.jsonObject ?: buildJsonObject { }
                    val message = "${err.str("code")}: ${err.str("message")}"
                    if (sid.isNotEmpty()) {
                        openWaiters.remove(sid)?.completeExceptionally(IllegalStateException(message))
                        itemHandlers.remove(sid)
                    } else {
                        // 连接级错误帧（无 streamId）：终结所有在途流。
                        connectionError = message
                        failAllWaiting(message)
                    }
                }
                "end" -> itemHandlers.remove(frame.str("streamId"))
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            connectionError = t.message ?: "WS failure"
            ready.completeExceptionally(t)
            failAllWaiting(connectionError!!)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            // 服务端主动关（4401 鉴权 / 4403 越权 / 1013 稍后再试）：连接级失败。
            connectionError = "WS closed: $code $reason"
            failAllWaiting(connectionError!!)
        }
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: ""

    // ── 取票与 URL ──────────────────────────────────────────────────────

    private suspend fun fetchWsTicket(baseUrl: String, token: String): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$baseUrl/api/tenant/ws-ticket")
                .header("Authorization", "Bearer $token")
                .post(buildJsonObject { }.toString().toRequestBody("application/json".toMediaType()))
                .build()
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw LyfclawApiError(resp.code, "ws-ticket", body)
                }
                json.parseToJsonElement(body).jsonObject["ticket"]
                    ?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("ws-ticket response missing ticket")
            }
        }

    companion object {
        /**
         * `http(s)://…[/api]` → `ws(s)://…/ws?ticket=…&scope=user`。
         *
         * 与 SSE 同源派生：`normalizeLyfclawBaseUrl` 已保证有 scheme、去尾斜杠；
         * 这里只把 API 前缀剥掉再换 ws scheme。ticket 只含 `[A-Za-z0-9_-.]`
         * （服务端签发），无需 URL 编码。
         */
        /** 由 baseUrl 生成与目标同 host[:port] 的 Origin（WS 握手 Origin==Host 栅栏用）。 */
        fun originFor(baseUrl: String): String {
            val url = normalizeLyfclawBaseUrl(baseUrl).toHttpUrlOrNull()
                ?: return normalizeLyfclawBaseUrl(baseUrl).removeSuffix("/api").trimEnd('/')
            val defaultPort = okhttp3.HttpUrl.defaultPort(url.scheme)
            return buildString {
                append(url.scheme).append("://").append(url.host)
                if (url.port != defaultPort) append(':').append(url.port)
            }
        }

        fun buildWsUrl(baseUrl: String, ticket: String): String {
            val base = normalizeLyfclawBaseUrl(baseUrl)
                .removeSuffix("/api")
            val wsScheme = when {
                base.startsWith("https://") -> "wss://"
                else -> "ws://"
            }
            return wsScheme + base.removePrefix("https://").removePrefix("http://") +
                "/ws?ticket=$ticket&scope=user"
        }
    }
}
