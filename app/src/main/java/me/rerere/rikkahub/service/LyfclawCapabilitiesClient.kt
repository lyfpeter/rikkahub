package me.rerere.rikkahub.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl
import me.rerere.rikkahub.utils.UpdateInfo
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

// ============ DTOs ============

/** 一条技能（`GET /api/tenant/skills` 列表项）。`bot` 是归属的 bot_label（内置技能为空）。 */
@Serializable
data class LyfclawSkill(
    val name: String,
    val description: String = "",
    val source: String = "",
    val origin: String = "",
    val bot: String = "",
    val enabled: Boolean = false,
    @SerialName("has_skill_md") val hasSkillMd: Boolean = false,
)

@Serializable
data class LyfclawSkillsResponse(
    val skills: List<LyfclawSkill> = emptyList(),
)

/** 一个插件（`GET /api/tenant/plugins` 列表项）。`enabled=null` 表示未覆盖（用平台默认）。 */
@Serializable
data class LyfclawPlugin(
    @SerialName("source_dir") val sourceDir: String,
    val enabled: Boolean? = null,
    val overridden: Boolean = false,
)

@Serializable
data class LyfclawPluginsResponse(
    val plugins: List<LyfclawPlugin> = emptyList(),
    val count: Int = 0,
)

/** 一个 MCP server（投影，不回显 headers / env）。 */
@Serializable
data class LyfclawMcpServer(
    val name: String,
    val transport: String = "",
    val url: String = "",
    val command: String = "",
    @SerialName("timeout_seconds") val timeoutSeconds: Int = 0,
    val source: String = "",
)

/** `GET /api/tenant/mcp/{bot_label}` 的完整状态。 */
@Serializable
data class LyfclawMcpState(
    @SerialName("bot_label") val botLabel: String = "",
    val servers: List<LyfclawMcpServer> = emptyList(),
    val total: Int = 0,
    @SerialName("baseline_names") val baselineNames: List<String> = emptyList(),
    @SerialName("disabled_names") val disabledNames: List<String> = emptyList(),
    val limits: JsonObject? = null,
)

/** `POST /api/tenant/web-sso/ticket` 的响应：60 秒单次 Web 免登票据。 */
@Serializable
data class LyfclawWebSsoTicket(
    val ticket: String = "",
    @SerialName("expires_at") val expiresAt: Long = 0,
    @SerialName("expires_in") val expiresIn: Int = 0,
)

/** `GET /api/tenant/usage/summary`：套餐上限 / 配额快照 / 月度预算。 */
@Serializable
data class LyfclawUsageSummary(
    @SerialName("tenant_id") val tenantId: String = "",
    @SerialName("plan_code") val planCode: String = "",
    val role: String = "",
    val limits: JsonObject? = null,
    val usage: JsonObject? = null,
    val budget: JsonObject? = null,
)

/** `GET /api/tenant/usage/metrics`：按维度 + 粒度的用量汇总。 */
@Serializable
data class LyfclawUsageMetricsItem(
    @SerialName("dimension_key") val dimensionKey: String = "",
    @SerialName("prompt_tokens") val promptTokens: Long = 0,
    @SerialName("completion_tokens") val completionTokens: Long = 0,
    @SerialName("total_tokens") val totalTokens: Long = 0,
    @SerialName("cache_read_tokens") val cacheReadTokens: Long = 0,
    @SerialName("cache_write_tokens") val cacheWriteTokens: Long = 0,
    @SerialName("reasoning_tokens") val reasoningTokens: Long = 0,
    @SerialName("estimated_cost_usd") val estimatedCostUsd: Double = 0.0,
    val period: String = "",
)

@Serializable
data class LyfclawUsageMetricsAggregated(
    @SerialName("prompt_tokens") val promptTokens: Long = 0,
    @SerialName("completion_tokens") val completionTokens: Long = 0,
    @SerialName("total_tokens") val totalTokens: Long = 0,
    @SerialName("cache_read_tokens") val cacheReadTokens: Long = 0,
    @SerialName("cache_write_tokens") val cacheWriteTokens: Long = 0,
    @SerialName("cache_hit_ratio") val cacheHitRatio: Double? = null,
    @SerialName("reasoning_tokens") val reasoningTokens: Long = 0,
    @SerialName("estimated_cost_usd") val estimatedCostUsd: Double = 0.0,
    @SerialName("unique_keys") val uniqueKeys: Int = 0,
)

@Serializable
data class LyfclawUsageReport(
    val items: List<LyfclawUsageMetricsItem> = emptyList(),
    val aggregated: LyfclawUsageMetricsAggregated = LyfclawUsageMetricsAggregated(),
)

// ============ Client ============

/**
 * lyfclaw 后端的「能力面」客户端：技能 / 插件 / MCP / 用量。
 *
 * 与 [LyfclawChatService]（专注对话流）分开，专做普通 REST CRUD；均以 bot_label 为键。
 * Agent 能力都在云端，客户端只负责读取与写回这些配置。
 */
class LyfclawCapabilitiesClient(
    private val okHttpClient: OkHttpClient,
    private val settingsStore: SettingsStore,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val jsonMediaType = "application/json".toMediaType()

    private fun baseUrl(): String =
        normalizeLyfclawBaseUrl(settingsStore.settingsFlow.value.lyfclawBaseUrl)

    private fun token(): String =
        settingsStore.settingsFlow.value.lyfclawToken
            ?: throw IllegalStateException("Not logged in to lyfclaw")

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** 执行一个请求并把响应体作为字符串返回；非 2xx 抛异常。 */
    private fun execute(request: Request, op: String): String =
        okHttpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("$op failed: ${resp.code} $body")
            }
            body
        }

    private fun get(path: String): Request = Request.Builder()
        .url("${baseUrl()}$path")
        .get()
        .header("Authorization", "Bearer ${token()}")
        .build()

    private fun post(path: String, body: JsonObject): Request = Request.Builder()
        .url("${baseUrl()}$path")
        .post(body.toString().toRequestBody(jsonMediaType))
        .header("Authorization", "Bearer ${token()}")
        .build()

    private fun put(path: String, body: JsonObject): Request = Request.Builder()
        .url("${baseUrl()}$path")
        .put(body.toString().toRequestBody(jsonMediaType))
        .header("Authorization", "Bearer ${token()}")
        .build()

    private fun delete(path: String): Request = Request.Builder()
        .url("${baseUrl()}$path")
        .delete()
        .header("Authorization", "Bearer ${token()}")
        .build()

    // ---- 技能 ----

    suspend fun fetchSkills(): List<LyfclawSkill> = withContext(Dispatchers.IO) {
        val body = execute(get("/api/tenant/skills"), "List skills")
        json.decodeFromString(LyfclawSkillsResponse.serializer(), body).skills
    }

    suspend fun installSkill(botLabel: String, source: String, packageId: String? = null) =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("bot_label", botLabel)
                put("source", source)
                if (!packageId.isNullOrBlank()) put("package_id", packageId)
            }
            execute(post("/api/tenant/skills/install", body), "Install skill")
        }

    suspend fun removeSkill(botLabel: String, packageId: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("bot_label", botLabel)
            put("package_id", packageId)
        }
        execute(post("/api/tenant/skills/remove", body), "Remove skill")
    }

    suspend fun setSkillEnabled(botLabel: String, packageId: String, enabled: Boolean) =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("bot_label", botLabel)
                put("package_id", packageId)
                put("enabled", enabled)
            }
            execute(post("/api/tenant/skills/enable", body), "Toggle skill")
        }

    // ---- 插件 ----

    suspend fun fetchPlugins(botLabel: String): List<LyfclawPlugin> = withContext(Dispatchers.IO) {
        val body = execute(get("/api/tenant/plugins?bot_label=${encode(botLabel)}"), "List plugins")
        json.decodeFromString(LyfclawPluginsResponse.serializer(), body).plugins
    }

    /** [enabled] 为 null 表示清除覆盖、回退平台默认。 */
    suspend fun togglePlugin(botLabel: String, sourceDir: String, enabled: Boolean?) =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("bot_label", botLabel)
                put("source_dir", sourceDir)
                put("enabled", enabled?.let { JsonPrimitive(it) } ?: JsonNull)
            }
            execute(post("/api/tenant/plugins/toggle", body), "Toggle plugin")
        }

    // ---- MCP ----

    suspend fun fetchMcp(botLabel: String): LyfclawMcpState = withContext(Dispatchers.IO) {
        val body = execute(get("/api/tenant/mcp/${encode(botLabel)}"), "Get MCP servers")
        json.decodeFromString(LyfclawMcpState.serializer(), body)
    }

    /** 整层写：一次性给出要生效的 [servers] 与被 [disabled] 停用的名字。 */
    suspend fun putMcpServers(
        botLabel: String,
        servers: List<LyfclawMcpServer>,
        disabled: List<String>,
    ): LyfclawMcpState = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put(
                "servers",
                JsonArray(
                    servers.map { s ->
                        buildJsonObject {
                            put("name", s.name)
                            if (s.transport.isNotBlank()) put("transport", s.transport)
                            if (s.url.isNotBlank()) put("url", s.url)
                            if (s.command.isNotBlank()) put("command", s.command)
                            if (s.timeoutSeconds > 0) put("timeout_seconds", s.timeoutSeconds)
                        }
                    }
                ),
            )
            put("disabled", JsonArray(disabled.map { JsonPrimitive(it) }))
        }
        val resp = execute(put("/api/tenant/mcp/${encode(botLabel)}/servers", body), "Save MCP servers")
        json.decodeFromString(LyfclawMcpState.serializer(), resp)
    }

    suspend fun deleteMcpServer(botLabel: String, name: String): LyfclawMcpState =
        withContext(Dispatchers.IO) {
            val body = execute(
                delete("/api/tenant/mcp/${encode(botLabel)}/servers/${encode(name)}"),
                "Delete MCP server",
            )
            json.decodeFromString(LyfclawMcpState.serializer(), body)
        }

    // ---- 用量 ----

    suspend fun fetchUsageSummary(): LyfclawUsageSummary = withContext(Dispatchers.IO) {
        val body = execute(get("/api/tenant/usage/summary"), "Get usage summary")
        json.decodeFromString(LyfclawUsageSummary.serializer(), body)
    }

    suspend fun fetchUsageMetrics(
        dimension: String = "model",
        granularity: String = "day",
        period: String = "month",
        startDate: String? = null,
        endDate: String? = null,
    ): LyfclawUsageReport = withContext(Dispatchers.IO) {
        val query = buildString {
            append("dimension=$dimension&granularity=$granularity&period=$period")
            if (!startDate.isNullOrBlank()) append("&start_date=${encode(startDate)}")
            if (!endDate.isNullOrBlank()) append("&end_date=${encode(endDate)}")
        }
        val body = execute(get("/api/tenant/usage/metrics?$query"), "Get usage metrics")
        json.decodeFromString(LyfclawUsageReport.serializer(), body)
    }

    // ---- Web 免登 SSO ----

    /**
     * 用当前 Bearer 换一枚 60 秒单次 Web 登录票据（`POST /api/tenant/web-sso/ticket`）。
     *
     * 空票据视为失败（抛出异常），由调用方回退打开 `/app` 登录页。
     */
    suspend fun createWebSsoTicket(): String = withContext(Dispatchers.IO) {
        val body = execute(
            post("/api/tenant/web-sso/ticket", buildJsonObject {}),
            "Create web SSO ticket",
        )
        val ticket = json.decodeFromString(LyfclawWebSsoTicket.serializer(), body).ticket
        if (ticket.isBlank()) throw IllegalStateException("Empty web SSO ticket")
        ticket
    }

    // ---- App 更新 ----

    /**
     * 拉取自托管更新 manifest（`GET /api/tenant/app-update`）。
     *
     * **未投放 → 返回 null**（客户端视作「无更新」，不报错）；其余非 2xx 抛异常。
     * `downloads[].url` 为相对路径（以 `/` 开头）时按当前 baseUrl 补成绝对。
     */
    suspend fun fetchAppUpdate(): UpdateInfo? = withContext(Dispatchers.IO) {
        val resp = okHttpClient.newCall(get("/api/tenant/app-update")).execute()
        resp.use {
            if (resp.code == 404) return@withContext null
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("Get app update failed: ${resp.code} $body")
            }
            val info = json.decodeFromString(UpdateInfo.serializer(), body)
            val base = baseUrl()
            info.copy(
                downloads = info.downloads.map { d ->
                    if (d.url.startsWith("/")) d.copy(url = "$base${d.url}") else d
                },
            )
        }
    }
}
