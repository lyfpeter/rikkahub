package me.rerere.rikkahub.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.common.http.SseEvent
import me.rerere.common.http.sseFlow
import me.rerere.rikkahub.data.datastore.SettingsStore
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import java.io.File
import java.io.IOException

@Serializable
data class LyfclawChatRequest(
    val bot_label: String,
    val text: String,
    val conversation_id: String? = null,
    val web_search: Boolean = false,
    // 幂等键（2026-12-06 P2）：outbox 重发带原 key，服务端同键去重/回放 done
    val idempotency_key: String? = null,
    // 图片来源（12-08 direct-media）：http(s) URL / data URL / 工作区绝对路径。
    // 先经 uploadImage 落到 bot 工作区再传路径；服务端 native 内联给视觉模型。
    val images: List<String>? = null,
)

@Serializable
data class LyfclawGroupChatRequest(
    val bot_labels: List<String>,
    val targets: List<String> = emptyList(),
    val text: String,
    val conversation_id: String,
    val web_search: Boolean = false,
    // 幂等键（2026-12-06 P2 与 1:1 对齐）：群轮 outbox 重发带原 key 去重
    val idempotency_key: String? = null,
)

@Serializable
data class LyfclawBot(
    val label: String,
    @SerialName("display_name") val displayName: String = "",
    val runtime: String = "",
    /** 运行时 bot_id（会话键 / 订阅键里那个）；配置里 direct bot 常无 bot_id，后端解析后回填。 */
    @SerialName("bot_id") val botId: String = "",
)

@Serializable
data class LyfclawBotsResponse(
    val bots: List<LyfclawBot> = emptyList(),
)

/** 服务端一条会话的摘要（`GET /api/tenant/sessions` 列表项）。 */
@Serializable
data class LyfclawSessionSummary(
    val id: String,
    @SerialName("conversation_id") val conversationId: String = "",
    @SerialName("bot_id") val botId: String = "",
    @SerialName("bot_label") val botLabel: String = "",
    val title: String = "",
    @SerialName("message_count") val messageCount: Int = 0,
    @SerialName("turn_count") val turnCount: Int = 0,
    @SerialName("updated_at") val updatedAt: Double = 0.0,
    @SerialName("principal_id") val principalId: String = "",
)

@Serializable
data class LyfclawSessionsResponse(
    val sessions: List<LyfclawSessionSummary> = emptyList(),
    val total: Int = 0,
)

/** 服务端会话分支（`GET /api/tenant/sessions/{id}/branches` 列表项，客户端分支 UI）。 */
@Serializable
data class LyfclawBranch(
    @SerialName("branch_id") val branchId: String,
    @SerialName("parent_branch_id") val parentBranchId: String = "",
    @SerialName("leaf_msg_id") val leafMsgId: Int = 0,
    @SerialName("created_at") val createdAt: Double = 0.0,
    val active: Boolean = false,
)

@Serializable
data class LyfclawBranchesResponse(
    val ok: Boolean = false,
    val branches: List<LyfclawBranch> = emptyList(),
)

/** 用户可选的一个 agent 运行时（后端白名单项）。id = AGENT_RUNTIME 取值。 */
@Serializable
data class LyfclawRuntime(
    val id: String,
    val label: String = "",
)

@Serializable
data class LyfclawRuntimesResponse(
    val runtimes: List<LyfclawRuntime> = emptyList(),
)

/**
 * 对接 lyfclaw 后端的核心对话服务。
 *
 * 发消息到 POST /api/tenant/chat/direct/stream，用 OkHttp streaming 逐行解析 SSE 事件。
 * lyfclaw 模式下跳过本地 AgentLoop / ChatRequestFactory / ChatToolFactory，
 * Agent 循环、工具执行、记忆管理全部由后端负责。
 */
class LyfclawChatService(
    private val okHttpClient: OkHttpClient,
    private val settingsStore: SettingsStore,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    companion object {
        /**
         * 服务端 keepalive comment 帧的发送间隔（`: keepalive`，直聊/订阅两条流都发）。
         * 超过该间隔未收到任何活动 ⇒ 判定链路已断（假挂断），见 [streamSse] 的断流归因。
         */
        const val KEEPALIVE_EXPECTED_INTERVAL_MS = 30_000L
    }

    /**
     * 创建 bot（POST /api/tenant/bots）。
     *
     * **不传 label**：标识由后端生成并统一管理，客户端只提供 display_name / system_prompt；
     * 响应里的 `bot.label` 才是后续请求要用的稳定标识。
     *
     * `channelTypes` 为接入通道（direct / wecom / feishu / weixin，可多选）；空 = 后端默认 direct。
     */
    suspend fun createBot(
        displayName: String,
        systemPrompt: String,
        runtime: String = "",
        channelTypes: List<String> = listOf("direct"),
    ): JsonObject = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val rtPart = if (runtime.isNotBlank()) ""","runtime":"${runtime.replace("\"","\\\"")}"""" else ""
        val chPart = if (channelTypes.isNotEmpty()) {
            val items = channelTypes.joinToString(",") { "\"${it.replace("\"", "\\\"")}\"" }
            ""","channel_types":[$items]"""
        } else ""
        val body = """{"display_name":"${displayName.replace("\"","\\\"")}","system_prompt":"${systemPrompt.replace("\"","\\\"").replace("\n","\\n")}"$rtPart$chPart}"""
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/bots")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw Exception("Create bot failed: ${resp.code} ${resp.body?.string()}")
            }
            json.parseToJsonElement(resp.body!!.string()).jsonObject
        }
    }

    suspend fun updateBot(botLabel: String, displayName: String?, systemPrompt: String?, runtime: String? = null) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val parts = mutableListOf<String>()
        if (displayName != null) parts.add("\"display_name\":\"${displayName.replace("\"","\\\"")}\"")
        if (systemPrompt != null) parts.add("\"system_prompt\":\"${systemPrompt.replace("\"","\\\"").replace("\n","\\n")}\"")
        // null = 不改运行时；""（空串）= 显式设为 auto。
        if (runtime != null) parts.add("\"runtime\":\"${runtime.replace("\"","\\\"")}\"")
        val body = "{${parts.joinToString(",")}}"
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/bots/$encoded")
            .put(body.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw Exception("Update bot failed: ${resp.code} ${resp.body?.string()}")
            }
        }
    }

    suspend fun deleteBot(botLabel: String) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/bots/$encoded")
            .delete()
            .header("Authorization", "Bearer $token")
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw Exception("Delete bot failed: ${resp.code} ${resp.body?.string()}")
            }
        }
    }

    suspend fun updateBotDisplayName(botLabel: String, displayName: String) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val body = """{"display_name":"${displayName.replace("\"", "\\\"")}"}"""
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/agents/$encoded")
            .put(
                okhttp3.RequestBody.create(
                    "application/json".toMediaTypeOrNull(),
                    body,
                )
            )
            .header("Authorization", "Bearer $token")
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw Exception("Update bot failed: ${resp.code}")
            }
        }
    }

    suspend fun fetchBots(): List<LyfclawBot> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/bots")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("List bots failed: ${resp.code} $body")
            }
            json.decodeFromString(LyfclawBotsResponse.serializer(), body).bots
        }
    }

    /**
     * 拉取当前用户在某 bot 下的会话列表（GET /api/tenant/sessions）。
     *
     * 用于把服务端上「本地还没有」的历史会话导入本地（`ChatService.importLyfclawSessions`）。
     * `botId` 非空时只回该 bot 的会话（后端按归属 + bot_id 过滤，过滤在分页之前）。
     */
    suspend fun listSessions(botId: String, limit: Int = 200): List<LyfclawSessionSummary> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedBot = java.net.URLEncoder.encode(botId, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions?limit=$limit&bot_id=$encodedBot")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("List sessions failed: ${resp.code} $body")
            }
            json.decodeFromString(LyfclawSessionsResponse.serializer(), body).sessions
        }
    }

    /**
     * 服务端会话分支列表（`GET /api/tenant/sessions/{session_id}/branches`）。
     *
     * 每条含 `branch_id / parent_branch_id / leaf_msg_id / created_at / active`；
     * 会话不存在 / 旧库无分支 → 空表（调用方按单分支处理，入口自动隐藏）。
     */
    suspend fun listBranches(sessionId: String): List<LyfclawBranch> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions/$encoded/branches")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("List branches failed: ${resp.code} $body")
            }
            json.decodeFromString(LyfclawBranchesResponse.serializer(), body).branches
        }
    }

    /**
     * 切换服务端会话活跃分支（`POST /api/tenant/sessions/{session_id}/branch/switch`）。
     *
     * 成功后服务端 bump rev，常驻订阅流会因 rev 跳号自动全量回拉——本方法返回
     * 即认为切换已受理；分支不存在等业务失败走 409 抛异常（与后端约定一致）。
     */
    suspend fun switchBranch(sessionId: String, branchId: String) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("branch_id", branchId)
        }.toString()
        val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions/$encoded/branch/switch")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Switch branch failed: ${resp.code} $body")
        }
    }

    // ── 会话写操作族（sessions 工作项轮 R18：archive/fork/title/delete/truncate）──

    /** 会话写操作共用的 POST 执行器（Bearer 之外的样板收拢在此）。 */
    private suspend fun postSessionAction(
        sessionId: String,
        action: String,
        payload: JsonObject,
        errorLabel: String,
    ): JsonObject = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions/$encoded/$action")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("$errorLabel failed: ${resp.code} $body")
            json.parseToJsonElement(body).jsonObject
        }
    }

    /** 归档 / 取消归档（软标记，幂等；服务端 bump rev，订阅流自动回拉）。 */
    suspend fun archiveSession(sessionId: String, botLabel: String, archived: Boolean) {
        postSessionAction(
            sessionId, "archive",
            buildJsonObject {
                put("bot_label", botLabel)
                put("archived", archived)
            },
            "Archive session",
        )
    }

    /** fork 出新会话（复制活动消息链）；返回新会话 id。 */
    suspend fun forkSession(sessionId: String, botLabel: String): String {
        val resp = postSessionAction(
            sessionId, "fork",
            buildJsonObject { put("bot_label", botLabel) },
            "Fork session",
        )
        return resp["session_id"]?.jsonPrimitive?.contentOrNull
            ?: throw Exception("Fork session: no session_id in response")
    }

    /** 重命名会话（`title=\"\"` 清除自定义标题）；返回服务端规整后的标题。 */
    suspend fun setSessionTitle(sessionId: String, botLabel: String, title: String): String {
        val resp = postSessionAction(
            sessionId, "title",
            buildJsonObject {
                put("bot_label", botLabel)
                put("title", title)
            },
            "Rename session",
        )
        return resp["title"]?.jsonPrimitive?.contentOrNull ?: title
    }

    /** 硬删除会话（不可恢复；服务端要求 confirm=true，会话运行中 409）。 */
    suspend fun deleteSession(sessionId: String, botLabel: String) {
        postSessionAction(
            sessionId, "delete",
            buildJsonObject {
                put("bot_label", botLabel)
                put("confirm", true)
            },
            "Delete session",
        )
    }

    /** 截断会话（软删 fromMessageId 起的消息）。首条消息不可截断（服务端 400）。 */
    suspend fun truncateSession(sessionId: String, botLabel: String, fromMessageId: Long) {
        postSessionAction(
            sessionId, "truncate",
            buildJsonObject {
                put("bot_label", botLabel)
                put("from_message_id", fromMessageId)
            },
            "Truncate session",
        )
    }

    // ── 定时任务增删改（R18：create/update/remove；list/toggle/runs 已有）──

    /** 创建定时任务（服务端归属校验 + tenant/owner 戳）。`cronExpr` 与 `runAt` 二选一。 */
    suspend fun createScheduleTask(
        botLabel: String,
        message: String,
        cronExpr: String = "",
        runAt: String = "",
        name: String = "",
        taskType: String = "cron",
    ): JsonObject = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val payload = buildJsonObject {
            put("bot_label", botLabel)
            put("message", message)
            put("cron_expr", cronExpr)
            put("run_at", runAt)
            put("task_type", taskType)
            put("name", name)
        }
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/schedule/create")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Create schedule failed: ${resp.code} $body")
            json.parseToJsonElement(body).jsonObject
        }
    }

    /** 更新己属定时任务（字段全可选，null = 不改）。 */
    suspend fun updateScheduleTask(
        taskId: String,
        message: String? = null,
        cronExpr: String? = null,
        runAt: String? = null,
        name: String? = null,
        enabled: Boolean? = null,
    ) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val payload = buildJsonObject {
            put("task_id", taskId)
            message?.let { put("message", it) }
            cronExpr?.let { put("cron_expr", it) }
            runAt?.let { put("run_at", it) }
            name?.let { put("name", it) }
            enabled?.let { put("enabled", it) }
        }
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/schedule/update")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        withContext(Dispatchers.IO) {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw Exception("Update schedule failed: ${resp.code} $body")
            }
        }
    }

    /** 删除己属定时任务（不可恢复）。 */
    suspend fun removeScheduleTask(taskId: String) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val payload = buildJsonObject { put("task_id", taskId) }
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/schedule/remove")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        withContext(Dispatchers.IO) {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw Exception("Remove schedule failed: ${resp.code} $body")
            }
        }
    }

    /** 工作区可 `@` 引用的文件条目（`GET /api/tenant/chat/direct/files`）。 */
    @Serializable
    data class LyfclawWorkspaceFile(
        val rel: String,
        val name: String = "",
        val size: Long = 0,
        val mtime: Double = 0.0,
        val dir: String = "",
        val path: String = "",
    )

    /**
     * 该 bot 工作区里可供 `@` 引用的文件（归属门在后端）：`q` 为 `@` 后的过滤词。
     * 与 web 端同一契约——插入 `@<rel>`，发送前展开为绝对路径 `path`。
     */
    suspend fun listWorkspaceFiles(
        botLabel: String,
        q: String = "",
        limit: Int = 30,
    ): List<LyfclawWorkspaceFile> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedBot = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val encodedQ = java.net.URLEncoder.encode(q, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/files?bot_label=$encodedBot&q=$encodedQ&limit=$limit")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List workspace files failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["files"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawWorkspaceFile.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /**
     * 读工作区内一个文本文件用于预览（`GET /api/tenant/files/content`）。
     * 二进制文件后端只回元信息 + reason（不回内容）；`limit`>0 时截断到该字节数。
     */
    suspend fun readWorkspaceFile(
        botLabel: String,
        path: String,
        limit: Int = 64_000,
    ): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedBot = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val encodedPath = java.net.URLEncoder.encode(path, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/files/content?bot_label=$encodedBot&path=$encodedPath&limit=$limit")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Read file failed: ${resp.code} $body")
            // 与 web 同契约：能预览回 {content, truncated}；二进制回 {content:"", reason}
            val obj = json.parseToJsonElement(body).jsonObject
            buildString {
                obj["content"]?.jsonPrimitive?.contentOrNull?.let { append(it) }
                obj["truncated"]?.jsonPrimitive?.takeIf { it.jsonPrimitive.booleanOrNull == true }
                    ?.let { append("\n…(已截断)") }
                obj["reason"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?.let { append("\n[$it]") }
            }
        }
    }

    /** 定时任务行（`GET /api/tenant/schedule/list`，归属过滤在后端）。
     *
     * `enabled` 服务端是 SQLite INTEGER（0/1），**不是 JSON boolean**。按 `Boolean` 严格解码
     * 会抛异常，而 [listScheduleTasks] 的 `runCatching.getOrNull()` 会把整行静默丢掉 →
     * 列表恒空（web 端 JS 把 1 当真值，故只有安卓端复现）。这里用 [JsonPrimitive] 容错读取，
     * 对外仍暴露 `enabled: Boolean`，两种形状都接受。
     */
    @Serializable
    data class LyfclawScheduleTask(
        val id: String,
        val name: String = "",
        val expr: String = "",
        val message: String = "",
        @SerialName("bot_label") val botLabel: String = "",
        @SerialName("enabled") private val enabledRaw: JsonPrimitive? = null,
        @SerialName("next_run") val nextRun: Double = 0.0,
        @SerialName("run_at") val runAt: String = "",
        @SerialName("task_type") val taskType: String = "cron",
    ) {
        val enabled: Boolean
            get() = enabledRaw?.booleanOrNull ?: ((enabledRaw?.intOrNull ?: 1) != 0)
    }

    /** 定时任务运行记录行（`GET /api/tenant/schedule/runs`）。 */
    @Serializable
    data class LyfclawScheduleRun(
        @SerialName("run_id") val runId: String,
        @SerialName("task_id") val taskId: String = "",
        @SerialName("started_at") val startedAt: Double = 0.0,
        @SerialName("finished_at") val finishedAt: Double = 0.0,
        val status: String = "",
        val result: String = "",
    )

    /**
     * 列己属定时任务（`GET /api/tenant/schedule/list`，服务端按归属过滤，返回协议含
     * 额外投递目标字段——用 ignoreUnknownKeys 忽略）。
     */
    suspend fun listScheduleTasks(): List<LyfclawScheduleTask> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/schedule/list")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List schedule failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["tasks"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawScheduleTask.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /**
     * 启停己属定时任务（`POST /api/tenant/schedule/toggle`；非己任务 404 抛异常）。
     */
    suspend fun toggleScheduleTask(taskId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("task_id", taskId)
            put("enabled", enabled)
        }.toString()
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/schedule/toggle")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty()
                throw Exception("Toggle schedule failed: ${resp.code} $body")
            }
        }
    }

    /**
     * 己属任务的运行记录（`GET /api/tenant/schedule/runs`；`taskId` 空时跨任务汇总）。
     */
    suspend fun listScheduleRuns(taskId: String = "", limit: Int = 50): List<LyfclawScheduleRun> =
        withContext(Dispatchers.IO) {
            val settings = settingsStore.settingsFlow.value
            val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
            val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

            val q = if (taskId.isBlank()) "" else "&task_id=${java.net.URLEncoder.encode(taskId, "UTF-8")}"
            val request = Request.Builder()
                .url("$baseUrl/api/tenant/schedule/runs?limit=$limit$q")
                .get()
                .header("Authorization", "Bearer $token")
                .build()

            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw Exception("Schedule runs failed: ${resp.code} $body")
                val arr = json.parseToJsonElement(body).jsonObject["runs"] as? JsonArray
                arr?.mapNotNull { el ->
                    runCatching {
                        json.decodeFromString(LyfclawScheduleRun.serializer(), el.toString())
                    }.getOrNull()
                } ?: emptyList()
            }
        }

    /** 租户允许 / 模型目录条目（`GET /api/tenant/models` 简化投影）。 */
    @Serializable
    data class LyfclawModelEntry(
        val id: String = "",
        val name: String = "",
        val provider: String = "",
    )

    /**
     * 租户可用模型候选（`GET /api/tenant/models`）。切主模型前给用户挑：
     * 后端 `POST /chat/direct/model` 仍会做候选复核（越界 / env 钉住 409），
     * 这里只做展示层。
     */
    suspend fun listModels(): List<LyfclawModelEntry> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/models")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List models failed: ${resp.code} $body")
            val root = json.parseToJsonElement(body).jsonObject
            // 形态：{catalog: [{provider, name, ...}], allow: [...], tenant_providers: [...]}
            val catalog = root["catalog"] as? JsonArray ?: return@use emptyList()
            val entries = catalog.mapNotNull { el ->
                (el as? JsonObject)?.let {
                    LyfclawModelEntry(
                        id = it["id"]?.jsonPrimitive?.contentOrNull
                            ?: it["name"]?.jsonPrimitive?.contentOrNull ?: "",
                        name = it["name"]?.jsonPrimitive?.contentOrNull ?: "",
                        provider = it["provider"]?.jsonPrimitive?.contentOrNull ?: "",
                    )
                }
            }
            // 允许清单存在时按它收窄展示（后端切换还会复核，这里只是第一层）
            val allow = (root["allow"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet()
            if (allow == null) entries else entries.filter { it.name in allow }
        }
    }

    /**
     * 切换己属 bot 主模型（`POST /api/tenant/chat/direct/model`，写租户覆盖层）。
     * 业务失败（租户配置权 / 候选越界 / env 钉住）→ 409/403/400 抛异常，由调用方提示。
     */
    suspend fun switchModel(botLabel: String, model: String) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("bot_label", botLabel)
            put("model", model)
        }.toString()
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/model")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty()
                throw Exception("Switch model failed: ${resp.code} $body")
            }
        }
    }

    /** 子 Agent 运行记录行（`GET /api/tenant/subagents/runs`）。 */
    @Serializable
    data class LyfclawSubagentRun(
        @SerialName("run_id") val runId: String = "",
        @SerialName("parent_conversation_id") val parentConversationId: String = "",
        val task: String = "",
        val depth: Int = 0,
        val status: String = "",
        @SerialName("created_at") val createdAt: Double = 0.0,
        @SerialName("ended_at") val endedAt: Double = 0.0,
        @SerialName("steps_used") val stepsUsed: Int = 0,
        @SerialName("elapsed_seconds") val elapsedSeconds: Double = 0.0,
        val error: String = "",
        @SerialName("answer_preview") val answerPreview: String = "",
    )

    /**
     * 子 Agent 运行记录（`GET /api/tenant/subagents/runs`，后端只回调用者归属会话的记录）。
     * `parent` 传会话键可收窄到当前会话。
     */
    suspend fun listSubagentRuns(
        parent: String = "",
        limit: Int = 50,
    ): List<LyfclawSubagentRun> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val q = if (parent.isBlank()) "" else "&parent=${java.net.URLEncoder.encode(parent, "UTF-8")}"
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/subagents/runs?limit=$limit$q")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Subagent runs failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["runs"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawSubagentRun.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /** 工作区目录树条目（`GET /api/tenant/files/tree`）。 */
    @Serializable
    data class LyfclawTreeEntry(
        val name: String,
        val rel: String,
        val type: String = "file",
        val size: Long = 0,
        val mtime: Double = 0.0,
        val hidden: Boolean = false,
        val noise: Boolean = false,
    )

    /**
     * 列工作区某目录的内容（只读浏览，2026-12-07 Top5 之 ⑤）。
     * `path` 为空 = 根；目录在前；符号链接与越界条目后端已剔除。
     */
    suspend fun listWorkspaceTree(
        botLabel: String,
        path: String = "",
        depth: Int = 1,
    ): List<LyfclawTreeEntry> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedBot = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val encodedPath = java.net.URLEncoder.encode(path, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/files/tree?bot_label=$encodedBot&path=$encodedPath&depth=$depth")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List tree failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["entries"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawTreeEntry.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /** 仓库文档元数据行（`GET /api/tenant/docs`，安卓「点子」文档查看数据源）。 */
    @Serializable
    data class LyfclawDocInfo(
        val name: String,
        val dir: String = "",
        val title: String = "",
        val size: Long = 0,
        val modified: String = "",
    )

    /** 列仓库 docs/ 下全部 .md 元数据（只读、平台共享；后端递归扫描，路径遍历防护在服务端）。 */
    suspend fun listDocs(): List<LyfclawDocInfo> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/docs")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List docs failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["docs"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawDocInfo.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /**
     * 读一篇仓库文档内容（`GET /api/tenant/docs/{name}`）。
     * name 为相对 docs/ 的 POSIX 路径（可含子目录）；逐段编码、保留 "/" 作路径分隔（与 web 同契约）。
     */
    suspend fun readDoc(name: String): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedName = name.split("/").joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") }
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/docs/$encodedName")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Read doc failed: ${resp.code} $body")
            json.parseToJsonElement(body).jsonObject["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }

    /** 服务端一个活跃登录会话（设备管理页数据源）。 */
    @Serializable
    data class LyfclawDeviceSession(
        val sid: String,
        @SerialName("device_id") val deviceId: String = "",
        @SerialName("client_type") val clientType: String = "",
        @SerialName("client_version") val clientVersion: String = "",
        @SerialName("user_agent") val userAgent: String = "",
        @SerialName("last_ip") val lastIp: String = "",
        @SerialName("created_at") val createdAt: Double = 0.0,
        @SerialName("last_seen_at") val lastSeenAt: Double = 0.0,
        val current: Boolean = false,
    )

    /**
     * 活跃登录会话列表（`GET /api/tenant/devices`，多端活跃提示 / 设备互踢数据源）。
     * `current=true` 是本设备会话；其余即「还有哪些设备登着」。
     */
    suspend fun listDeviceSessions(): List<LyfclawDeviceSession> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/devices")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("List devices failed: ${resp.code} $body")
            val arr = json.parseToJsonElement(body).jsonObject["devices"] as? JsonArray
            arr?.mapNotNull { el ->
                runCatching {
                    json.decodeFromString(LyfclawDeviceSession.serializer(), el.toString())
                }.getOrNull()
            } ?: emptyList()
        }
    }

    /**
     * 撤销另一台设备的登录会话（`DELETE /api/tenant/devices/{sid}`，设备互踢）；
     * 撤自己返回 409（要走正常登出）。
     */
    suspend fun revokeDeviceSession(sid: String) = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/devices/$sid")
            .delete()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty()
                throw Exception("Revoke device failed: ${resp.code} $body")
            }
        }
    }

    /** 拉取用户可选的 agent 运行时候选（GET /api/tenant/bots/runtimes，后端白名单）。 */
    suspend fun fetchRuntimes(): List<LyfclawRuntime> = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/bots/runtimes")
            .get()
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("List runtimes failed: ${resp.code} $body")
            }
            json.decodeFromString(LyfclawRuntimesResponse.serializer(), body).runtimes
        }
    }

    /**
     * 上传音频文件到 bot 工作区（`POST /api/tenant/chat/direct/upload`，裸 body）。
     *
     * 返回后端落盘后的**绝对路径**——STT（`voice_stt`）要的正是这个路径（后端在工作区里
     * 读文件转写），不是客户端本地路径。沿用 `_chat_upload_impl` 的裸 body 契约
     * （`UploadFile` 需 `python-multipart`，离线部署不便，故后端用裸 body）。
     *
     * @return 后端返回的 `path` 字段（工作区内绝对路径）。
     */
    suspend fun uploadAudio(
        botLabel: String,
        file: File,
        filename: String = file.name,
    ): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val encodedBot = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val encodedName = java.net.URLEncoder.encode(filename, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/upload?bot_label=$encodedBot&filename=$encodedName")
            .post(file.asRequestBody("audio/wav".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("Upload audio failed: ${resp.code} $body")
            }
            json.parseToJsonElement(body).jsonObject["path"]
                ?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: throw Exception("Upload audio returned no path: $body")
        }
    }

    /**
     * 上传图片到 bot 工作区（`POST /api/tenant/chat/direct/upload`，裸 body）。
     *
     * 与 [uploadAudio] 同一端点，MIME 按扩展名给 image 类型；返回工作区内**绝对路径**，
     * 由 [sendMessage] 的 `images` 字段带给服务端做 native 视觉内联（12-08 direct-media）。
     */
    suspend fun uploadImage(
        botLabel: String,
        file: File,
        filename: String = file.name,
    ): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val mime = when (file.extension.lowercase()) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            else -> "image/jpeg"
        }
        val encodedBot = java.net.URLEncoder.encode(botLabel, "UTF-8")
        val encodedName = java.net.URLEncoder.encode(filename, "UTF-8")
        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/upload?bot_label=$encodedBot&filename=$encodedName")
            .post(file.asRequestBody(mime.toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("Upload image failed: ${resp.code} $body")
            }
            json.parseToJsonElement(body).jsonObject["path"]
                ?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: throw Exception("Upload image returned no path: $body")
        }
    }

    /**
     * 后端语音合成（`POST /api/tenant/voice/tts`，12-08 direct-media）：把回复文本交
     * 给后端 TTS（服务端 REST API），返回合成的音频字节。
     *
     * @return 音频字节；合成失败 / 无内容返回 null（调用方静默跳过，不打断聊天）。
     */
    suspend fun synthesize(
        text: String,
        voice: String? = null,
        speed: Float? = null,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("text", text)
            put("include_audio", true)
            if (!voice.isNullOrBlank()) put("voice", voice)
            if (speed != null) put("speed", speed)
        }.toString()

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/voice/tts")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@runCatching null
                val obj = json.parseToJsonElement(body).jsonObject
                if (obj["success"]?.jsonPrimitive?.contentOrNull != "true") return@runCatching null
                val b64 = obj["audio_base64"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
                android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            }
        }.getOrNull()
    }

    /**
     * 后端语音识别（`POST /api/tenant/voice/stt`）：把工作区内的音频路径交给后端转写。
     *
     * **客户端不做任何转写**——识别在服务端完成，只回文本。
     *
     * @return 转写文本；无语音 / 失败时为空串。
     */
    suspend fun transcribe(
        filePath: String,
        language: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("file_path", filePath)
            if (!language.isNullOrBlank()) put("language", language)
        }.toString()

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/voice/stt")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("STT failed: ${resp.code} $body")
            }
            val obj = json.parseToJsonElement(body).jsonObject
            if (obj["success"]?.jsonPrimitive?.contentOrNull == "false") {
                throw Exception(obj["error"]?.jsonPrimitive?.contentOrNull ?: "Speech recognition failed")
            }
            obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        }
    }

    /**
     * 回传工具审批决策（`POST /api/tenant/sessions/{session_id}/tool-approval`）。
     *
     * 服务端 `decide_approval` 幂等：重复 / 未知 id / 过期 → `ok=false` 带 reason
     * （不算异常）；网络失败才抛。移动端审批闭环（2026-12-06 前该端点是哑的，
     * 客户端也从不调用——决策只写本地态，服务端审批核一直挂起）。
     */
    suspend fun submitToolApproval(
        sessionId: String,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
    ): Boolean = withContext(Dispatchers.IO) {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val payload = buildJsonObject {
            put("toolCallId", toolCallId)
            put("approved", approved)
            if (reason.isNotBlank()) put("reason", reason)
        }.toString()

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions/$sessionId/tool-approval")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .build()

        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("tool-approval failed: ${resp.code} $body")
            json.parseToJsonElement(body).jsonObject["ok"]?.jsonPrimitive?.booleanOrNull == true
        }
    }

    /**
     * 发送消息到 lyfclaw 后端，返回 SSE 事件流。
     *
     * 使用 OkHttp streaming 模式逐行读取 SSE 响应，每解析到一条完整事件就 emit，
     * 不等整个响应结束。这保证了流式渲染体验——前端可以逐 token 看到 delta。
     *
     * @param botLabel 目标 bot 标签
     * @param text 用户消息文本
     * @param conversationId 会话 ID（可选，首次对话为 null）
     */
    fun sendMessage(
        botLabel: String,
        text: String,
        conversationId: String? = null,
        idempotencyKey: String? = null,
        images: List<String>? = null,
    ): Flow<LyfclawSseEvent> = flow {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val requestBody = json.encodeToString(
            LyfclawChatRequest.serializer(),
            LyfclawChatRequest(botLabel, text, conversationId, idempotency_key = idempotencyKey, images = images),
        ).toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/direct/stream")
            .post(requestBody)
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .build()

        emitAll(streamSse(request))
    }

    /**
     * 应用内多 Bot 群聊：一次请求由后端**串行**编排成员 bot，事件里多出 `speaker` 边界
     * （每条回复前发一次，标明发言人），用于客户端为不同发言人分节点渲染。
     *
     * @param botLabels 群成员（全部）
     * @param targets 本轮发言人（空 = 全员）
     * @param conversationId 群裸 id（`grp-<uuid>`）
     */
    fun groupStream(
        botLabels: List<String>,
        targets: List<String>,
        text: String,
        conversationId: String,
        idempotencyKey: String? = null,
    ): Flow<LyfclawSseEvent> = flow {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")

        val requestBody = json.encodeToString(
            LyfclawGroupChatRequest.serializer(),
            LyfclawGroupChatRequest(botLabels, targets, text, conversationId, idempotency_key = idempotencyKey),
        ).toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/chat/group/stream")
            .post(requestBody)
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .build()

        emitAll(streamSse(request))
    }

    /**
     * 执行一个 SSE 请求并解析为 [LyfclawSseEvent] 流（`sendMessage` / `groupStream` 共用）。
     */
    private fun streamSse(request: Request): Flow<LyfclawSseEvent> = callbackFlow {
        val call = okHttpClient.newCall(request)

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                trySend(LyfclawSseEvent.Error(e.message ?: "Network error"))
                close(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: ""
                    trySend(LyfclawSseEvent.Error("lyfclaw request failed: ${response.code} $errorBody"))
                    response.close()
                    close()
                    return
                }

                val source = response.body?.source()
                if (source == null) {
                    trySend(LyfclawSseEvent.Error("Empty response body"))
                    response.close()
                    close()
                    return
                }

                try {
                    var currentEvent = ""
                    val dataBuilder = StringBuilder()
                    // M2 活性追踪：任何真实事件/心跳都刷新（服务端每 30s 一条 keepalive）。
                    // catch 里据此归因：断流前静默远超 keepalive 间隔 = 弱网「假挂断」
                    // （OkHttp readTimeout 10min 才掐），而非服务端活跃中出错。
                    var lastActivityAt = System.currentTimeMillis()

                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break

                        when {
                            // SSE comment / keepalive —— 连接活性信号（M2：非静默丢弃，
                            // 上报 Keepalive 供 UI 判「连接活着但静默」vs「假挂断」）
                            line.startsWith(":") -> {
                                lastActivityAt = System.currentTimeMillis()
                                trySend(LyfclawSseEvent.Keepalive)
                            }

                            line.startsWith("event: ") -> {
                                currentEvent = line.removePrefix("event: ").trim()
                            }

                            line.startsWith("data: ") -> {
                                if (dataBuilder.isNotEmpty()) dataBuilder.append("\n")
                                dataBuilder.append(line.removePrefix("data: ").trim())
                            }

                            line.isBlank() -> {
                                // 空行 = 事件边界
                                val data = dataBuilder.toString().trim()
                                if (data.isNotBlank()) {
                                    lastActivityAt = System.currentTimeMillis()
                                    val event =
                                        parseSseEvent(currentEvent.ifBlank {
                                            data.substringBefore("\"type\":\"", "").let {
                                                // data 里带 type 字段时从 JSON 解析，否则用 event 名
                                                ""
                                            }
                                        }, data)
                                    if (event != null) trySend(event)
                                }
                                currentEvent = ""
                                dataBuilder.clear()
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!isClosedForSend) {
                        // M2 断流归因：距最后一次活动（事件或 keepalive）远超心跳间隔，
                        // 说明链路早断了、OkHttp 直到 readTimeout 才报错 → 提示可重试的假挂断
                        val silentMillis = System.currentTimeMillis() - lastActivityAt
                        val stalledNote = if (silentMillis > KEEPALIVE_EXPECTED_INTERVAL_MS) {
                            " (连接已静默 ${silentMillis / 1000}s，疑似网络中断，请重试)"
                        } else ""
                        trySend(LyfclawSseEvent.Error((e.message ?: "SSE parse error") + stalledNote))
                    }
                } finally {
                    response.close()
                    close()
                }
            }
        })

        awaitClose {
            call.cancel()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 订阅某个会话的后端推送流（`GET /api/tenant/sessions/{sessionId}/stream`）。
     *
     * 首帧是当前全量 `snapshot`（进会话即校准），后续为 `node_update`/`snapshot` 实时帧
     * ——定时任务等主动投递的结果即由此秒级送达。`sessionId` 是 **scoped** 键
     * `bot:<bot_id>:conv:<cid>`（来自 `sendMessage` 的 `meta.session_id`），须 URL 编码。
     *
     * 连接结束/失败时流会关闭，重连由调用方（`ChatVM`）用 `retry` 决定。
     */
    fun subscribeSession(sessionId: String): Flow<LyfclawSseEvent> = flow {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(sessionId, "UTF-8")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/sessions/$encoded/stream")
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .build()

        emitAll(
            okHttpClient.sseFlow(request).mapNotNull { ev ->
                when (ev) {
                    is SseEvent.Event -> parseSseEvent(ev.type ?: "", ev.data)
                    else -> null
                }
            }
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Bot 级 SSE 订阅（`GET /api/tenant/bots/{bot_label}/stream`）。
     *
     * 一条连接接收该 bot 下所有会话的定时任务推送。
     * 事件 payload 携带 `conversation_id` 和 `session_id`，由调用方分发到对应会话。
     */
    fun subscribeBot(botLabel: String): Flow<JsonObject> = flow {
        val settings = settingsStore.settingsFlow.value
        val baseUrl = me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl(settings.lyfclawBaseUrl)
        val token = settings.lyfclawToken ?: throw IllegalStateException("Not logged in to lyfclaw")
        val encoded = java.net.URLEncoder.encode(botLabel, "UTF-8")

        val request = Request.Builder()
            .url("$baseUrl/api/tenant/bots/$encoded/stream")
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .build()

        emitAll(
            okHttpClient.sseFlow(request).mapNotNull { ev ->
                when (ev) {
                    is SseEvent.Event -> {
                        runCatching { json.parseToJsonElement(ev.data) as? JsonObject }.getOrNull()
                    }
                    else -> null
                }
            }
        )
    }.flowOn(Dispatchers.IO)

    /**
     * 解析单条 SSE 事件的 data 字段（JSON）为 LyfclawSseEvent。
     */
    private fun parseSseEvent(eventType: String, data: String): LyfclawSseEvent? {
        return try {
            val obj = json.parseToJsonElement(data) as JsonObject
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: eventType
            when (type) {
                "meta" -> {
                    val cid = obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                    if (cid != null) {
                        LyfclawSseEvent.Meta(cid, obj["session_id"]?.jsonPrimitive?.contentOrNull)
                    } else null
                }
                "delta" -> {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: ""
                    val transient = obj["transient"]?.jsonPrimitive?.contentOrNull == "true"
                    LyfclawSseEvent.Delta(text, transient)
                }
                "done" -> LyfclawSseEvent.Done(
                    text = obj["text"]?.jsonPrimitive?.contentOrNull ?: "",
                    conversationId = obj["conversation_id"]?.jsonPrimitive?.contentOrNull,
                    sessionId = obj["session_id"]?.jsonPrimitive?.contentOrNull,
                )
                "cancelled" -> LyfclawSseEvent.Cancelled(
                    obj["conversation_id"]?.jsonPrimitive?.contentOrNull
                )
                "error" -> LyfclawSseEvent.Error(
                    obj["error"]?.jsonPrimitive?.contentOrNull ?: "Unknown error"
                )
                "node_update" -> {
                    val nodeId = obj["nodeId"]?.jsonPrimitive?.contentOrNull ?: return null
                    val isGenerating = obj["isGenerating"]?.jsonPrimitive?.contentOrNull != "false"
                    LyfclawSseEvent.NodeUpdate(nodeId, isGenerating, obj["node"]?.jsonObject)
                }
                "snapshot" -> LyfclawSseEvent.Snapshot(obj)
                "session_updated" -> {
                    // 会话级增量信号（服务端 P2 增量化）：只带 rev（几十字节）。
                    // rev 连续 → 无动作；跳号 → 客户端拉全量（detectRevGap 判定）
                    val rev = obj["rev"]?.jsonPrimitive?.longOrNull ?: 0L
                    val sid = obj["session_id"]?.jsonPrimitive?.contentOrNull ?: ""
                    LyfclawSseEvent.SessionUpdated(sid, rev)
                }
                "speaker" -> LyfclawSseEvent.Speaker(
                    botLabel = obj["bot_label"]?.jsonPrimitive?.contentOrNull ?: return null,
                    displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull ?: "",
                )
                "tool" -> {
                    val toolName = obj["tool_name"]?.jsonPrimitive?.contentOrNull ?: ""
                    val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull ?: ""
                    LyfclawSseEvent.Tool(toolName, callId, obj["text"]?.jsonPrimitive?.contentOrNull ?: "")
                }
                "approval" -> {
                    // 审批事件桥（sessions/approval_events.py）：{kind: request|decided|expired, approval}
                    val kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: return null
                    val approval = obj["approval"]?.jsonObject ?: return null
                    LyfclawSseEvent.Approval(kind, approval)
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }
}

/** lyfclaw SSE 事件 */
sealed class LyfclawSseEvent {
    /**
     * [conversationId] 是后端返回的**裸**外部会话 id（如 `4010d84e`）；
     * [sessionId] 是 **scoped** 会话键 `bot:<bot_id>:conv:<cid>`，用于订阅实时推送流
     * （订阅端点是 `GET /api/tenant/sessions/{sessionId}/stream`，与发送端点不同）。
     */
    data class Meta(val conversationId: String, val sessionId: String? = null) : LyfclawSseEvent()
    /** [transient] = 可原地替换的临时进度帧（前端应丢弃，避免残留转圈文本）。 */
    data class Delta(val text: String, val transient: Boolean = false) : LyfclawSseEvent()
    data class Tool(val toolName: String, val callId: String, val raw: String) : LyfclawSseEvent()
    /**
     * 结构化节点快照：`node.messages[].parts[]` 携带 reasoning / tool / text 三类 part，
     * 由 `ChatService` 映射成 [me.rerere.ai.ui.UIMessagePart] 以渲染 agent 执行过程。
     */
    data class NodeUpdate(
        val nodeId: String,
        val isGenerating: Boolean,
        val node: JsonObject?,
    ) : LyfclawSseEvent()
    /**
     * 全量快照：`payload.conversation.messageNodes[]` 为当前会话的消息树。
     * `payload.rev` = 服务端 `sessions.rev` 修订号（读不到/旧服务端 → 0）：
     * 客户端据此做跳号检测——跳号即全量回拉，不逐帧补洞。
     */
    data class Snapshot(val payload: JsonObject?) : LyfclawSseEvent() {
        private val conversationId: String?
            get() = payload?.get("conversation")?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull

        fun sessionIdIfPresent(): String? = conversationId

        fun revIfPresent(): Long =
            payload?.get("rev")?.jsonPrimitive?.longOrNull ?: 0L
    }
    /**
     * 审批事件（订阅流，服务端 sessions/approval_events.py 桥）：
     * `kind=request` 新审批待决（approval 里带 toolCallId/工具名/摘要/风险级），
     * `kind=decided|expired` 决策或超时落地（客户端撤卡）。
     */
    data class Approval(
        val kind: String,
        val approval: JsonObject,
    ) : LyfclawSseEvent() {
        val toolCallId: String
            get() = approval["id"]?.jsonPrimitive?.contentOrNull ?: ""

        val toolName: String
            get() = approval["tool_name"]?.jsonPrimitive?.contentOrNull ?: ""

        val summary: String
            get() = approval["summary"]?.jsonPrimitive?.contentOrNull ?: ""

        val riskLevel: String
            get() = approval["risk_level"]?.jsonPrimitive?.contentOrNull ?: "high"
    }

    /**
     * 会话级增量信号（服务端 `session_updated_event`）：只带 rev，不带消息树。
     * 连续 → 零动作（省去旧版「每个信号重算全量快照」的 O(消息树) 开销）；
     * 跳号（差 ≥2 / 回退）→ 拉全量快照对齐（[ChatService.applyRemoteUpdate]）。
     */
    data class SessionUpdated(val sessionId: String, val rev: Long) : LyfclawSseEvent()

    /**
     * SSE 心跳 comment 帧（服务端 `: keepalive`，直聊/订阅两条流都发）。
     * M2：此前被静默丢弃——连接活着但 UI 无从得知，弱网「假挂断」不可判。
     * 收到 = 链路通畅（即使无业务事件）；上层据此刷新「连接存活」状态。
     */
    data object Keepalive : LyfclawSseEvent()

    /**
     * 群聊发言人边界：其后到下一个 Speaker 之前的所有 delta/node_update 都属于该 bot。
     * 客户端据此为每位发言人开一个新的 assistant 消息节点（标注 [displayName]）。
     */
    data class Speaker(val botLabel: String, val displayName: String = "") : LyfclawSseEvent()
    data class Done(
        val text: String,
        val conversationId: String?,
        val sessionId: String? = null,
    ) : LyfclawSseEvent()
    data class Cancelled(val conversationId: String?) : LyfclawSseEvent()
    data class Error(val message: String) : LyfclawSseEvent()
}
