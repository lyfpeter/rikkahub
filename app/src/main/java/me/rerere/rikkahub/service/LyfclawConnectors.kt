package me.rerere.rikkahub.service

import kotlinx.serialization.Serializable

/**
 * 内置连接器（`GET /api/tenant/connectors`）。
 *
 * 服务端把「MCP server 模板 + 官方授权页 + 逐步引导」打包成数据下发，客户端只需
 * 渲染步骤、收集凭据并回传，**不让用户手写 MCP 配置**（transport/url/headers
 * 全部由服务端 `server_template` 落库）。
 */
@Serializable
data class LyfclawConnectorField(
    val name: String = "",
    val label: String = "",
    val secret: Boolean = true,
    val placeholder: String = "",
    val help: String = "",
)

@Serializable
data class LyfclawConnector(
    val id: String = "",
    val title: String = "",
    val category: String = "",
    val description: String = "",
    val docs_url: String = "",
    val auth_url: String = "",
    val auth_steps: List<String> = emptyList(),
    val credential_fields: List<LyfclawConnectorField> = emptyList(),
    val bound_bots: List<String> = emptyList(),
    val status: String = "",
)

/** `GET /api/tenant/connectors` 的响应（只需要连接器清单与可选 bot 标签）。 */
@Serializable
data class LyfclawConnectorsResponse(
    val ok: Boolean = false,
    val connectors: List<LyfclawConnector> = emptyList(),
    val bots: List<String> = emptyList(),
)

/**
 * 粘贴内容的凭据归一化：授权回跳是 `…#access_token=…&…`，用户往往整条地址
 * 粘过来，这里自动截出 token；已经是裸 token 时原样返回。
 */
fun extractLyfclawCredential(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    val matched = Regex("(?:^|[?&#])access_token=([^&#]+)").find(trimmed) ?: return trimmed
    return matched.groupValues[1].trim()
}
