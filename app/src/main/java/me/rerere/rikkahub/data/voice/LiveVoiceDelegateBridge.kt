package me.rerere.rikkahub.data.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * GPT-Live 委托桥（voice-live-full-duplex P3）：DataChannel（Live 模型）↔
 * `/ws` `voice_delegate` 流（lyfclaw Agent）的中继。
 *
 * 数据流（每条委托一条 call_id，请求-响应配对）::
 *
 *     Live `delegation.request{callId, utterance, …}`（事件通道文本）
 *       → 桥解析 → WS data{kind:"delegate", call_id, utterance} 上行
 *     WS item{kind:"progress"|"result"|"error", call_id, …}
 *       → 桥装配 → Live `delegation.result{callId, text, spoken}` 回填
 *
 * **协议假设声明（P0 待验）**：delegation 事件的确切 schema（事件名 / 字段名 /
 * 回填格式）源自后端 `gpt_live.py` 的 client-delegation 模式假设，OpenAI 文档
 * 与实现可能有出入——桥的事件解析集中在 [parseDelegationRequest] /
 * [buildDelegationResult] 两个纯函数，P0 实测后只改这两处。
 *
 * 超时：委托等待由后端 `VOICE_DELEGATE_TIMEOUT` 兜底（默认 120s）；桥不重复设时，
 * 只在 Live 会话关闭时取消未决（WS cancel + 端上作废）。
 */
class LiveVoiceDelegateBridge(
    private val wsClient: LyfclawWsClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var streamId: String? = null

    /** 未决委托：call_id → 是否已有响应（重复 result 丢弃）。 */
    private val pendingCalls = mutableSetOf<String>()

    /**
     * 开 voice_delegate 流（幂等；转发参数见后端 ws/voice_delegate.py open payload）。
     *
     * @param onDelegateResult 每条委托终态（result/error 文本化）上抛，供 UI/播报。
     */
    suspend fun start(
        conversationId: String,
        botLabel: String,
        /** 往 Live 事件通道回发文本（session.sendEvent）。 */
        sendToLive: (String) -> Boolean,
        onDelegateResult: ((callId: String, spokenOrError: String, ok: Boolean) -> Unit)? = null,
    ) {
        if (streamId != null) return
        wsClient.connect()
        val payload = buildJsonObject {
            put("conversation_id", conversationId)
            put("bot_label", botLabel)
        }
        streamId = wsClient.openStream(
            endpoint = ENDPOINT,
            payload = payload,
        ) { item -> onWsItem(item, sendToLive, onDelegateResult) }
    }

    /** Live 事件通道消息入口（session.onEvent 直通）。解析见 [parseDelegationRequest]。 */
    fun onLiveEvent(raw: String) {
        val sid = streamId ?: return
        val request = parseDelegationRequest(json, raw) ?: return
        pendingCalls += request.callId
        val uplink = buildJsonObject {
            put("kind", "delegate")
            put("call_id", request.callId)
            put("utterance", request.utterance)
        }
        runCatching { wsClient.sendData(sid, uplink.toString()) }
    }

    /** 会话收尾：取消流 + 作废未决 + 断开 WS。 */
    fun stop() {
        streamId?.let { runCatching { wsClient.cancelStream(it) } }
        streamId = null
        pendingCalls.clear()
        runCatching { wsClient.disconnect() }
    }

    private fun onWsItem(
        item: JsonObject,
        sendToLive: (String) -> Boolean,
        onDelegateResult: ((String, String, Boolean) -> Unit)?,
    ) {
        val kind = item.str("kind")
        val callId = item.str("call_id")
        if (kind !in WS_TERMINAL_KINDS) return // progress：P2 阶段不处理（无播报通道接线）
        if (!pendingCalls.remove(callId)) return // 已终态 / 非本桥发出：丢弃

        val ok = kind == "result"
        val text = if (ok) {
            item.str("spoken").ifBlank { item.str("text") }
        } else {
            "${item.str("code")}: ${item.str("message")}"
        }
        sendToLive(buildDelegationResult(json, callId, text, ok, item.str("text")))
        onDelegateResult?.invoke(callId, text, ok)
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: ""

    companion object {
        const val ENDPOINT = "voice_delegate"

        /** 委托事件名前缀（`delegation.request` / 未知变体都命中，P0 实测后收窄）。 */
        const val DELEGATION_TYPE_PREFIX = "delegation"

        private val WS_TERMINAL_KINDS = setOf("result", "error")

        /**
         * Live delegation 请求 → 委托上行的三元组；非委托事件返回 null。
         *
         * 容错策略（fail-closed 不臆造）：未知事件名 / 缺 callId / 空 utterance
         * 一律 null（不上行，由 Live 模型自然处理用户话语）。
         */
        fun parseDelegationRequest(json: Json, raw: String): DelegateRequest? {
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }
                .getOrElse { return null }
            val type = obj.strOrNull("type") ?: obj.strOrNull("event")
            if (type?.startsWith(DELEGATION_TYPE_PREFIX) != true) return null
            val callId = obj.strOrNull("callId")
                ?: obj.strOrNull("call_id")
                ?: return null
            val utterance = obj.strOrNull("utterance")
                ?: obj.strOrNull("text")
                    ?.takeIf { it.isNotBlank() }
                ?: return null
            return DelegateRequest(callId, utterance)
        }

        /** WS 终态 → Live `delegation.result` 回填文本。 */
        fun buildDelegationResult(json: Json, callId: String, text: String, ok: Boolean, fullText: String): String =
            buildJsonObject {
                put("type", "delegation.result")
                put("callId", callId)
                put("text", text)
                if (ok && fullText.isNotBlank()) put("fullText", fullText)
                if (!ok) put("error", true)
            }.toString()

        private fun JsonObject.strOrNull(key: String): String? =
            this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    /** Live 委托请求的最小投影。 */
    data class DelegateRequest(val callId: String, val utterance: String)
}
