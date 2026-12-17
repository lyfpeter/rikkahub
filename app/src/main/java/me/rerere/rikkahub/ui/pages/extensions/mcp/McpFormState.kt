package me.rerere.rikkahub.ui.pages.extensions.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.rikkahub.service.LyfclawMcpServer

const val MCP_SOURCE_PLATFORM = "platform"
const val MCP_SOURCE_TENANT = "tenant"
const val MCP_TRANSPORT_STDIO = "stdio"

private const val MCP_DEFAULT_TIMEOUT_SECONDS = 60
private val mcpNamePattern = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

/** Server-side limits returned by `GET /api/tenant/mcp/{bot_label}`. */
data class McpLimits(
    val allowedTransports: List<String> = listOf("streamable-http", "sse", "stdio"),
    val maxServersPerBot: Int = 20,
    val timeoutMin: Int = 1,
    val timeoutMax: Int = 600,
    val reservedNamePrefix: String = "lyfclaw-",
) {
    companion object {
        fun fromJson(raw: JsonObject?): McpLimits {
            val defaults = McpLimits()
            if (raw == null) return defaults

            val transports = raw.stringList("allowed_transports")
                ?.filter { it.isNotBlank() }
                ?.takeIf { it.isNotEmpty() }
                ?: defaults.allowedTransports
            val maxServers = raw.intValue("max_servers_per_bot")
                ?.takeIf { it > 0 }
                ?: defaults.maxServersPerBot
            val timeoutRange = raw["timeout_seconds_range"] as? JsonArray
            val timeoutMin = timeoutRange?.getOrNull(0)?.primitiveInt()
                ?: defaults.timeoutMin
            val timeoutMax = timeoutRange?.getOrNull(1)?.primitiveInt()
                ?: defaults.timeoutMax
            val validRange = timeoutMin in 0..timeoutMax
            return McpLimits(
                allowedTransports = transports,
                maxServersPerBot = maxServers,
                timeoutMin = if (validRange) timeoutMin else defaults.timeoutMin,
                timeoutMax = if (validRange) timeoutMax else defaults.timeoutMax,
                reservedNamePrefix = raw.stringValue("reserved_name_prefix")
                    ?: defaults.reservedNamePrefix,
            )
        }
    }
}

/** Editable fields for one MCP server. Inapplicable transport fields are cleared on build. */
data class McpFormState(
    val name: String = "",
    val transport: String = MCP_TRANSPORT_STDIO,
    val url: String = "",
    val command: String = "",
    val timeoutSeconds: String = MCP_DEFAULT_TIMEOUT_SECONDS.toString(),
) {
    fun toServer(): LyfclawMcpServer {
        val normalizedTransport = transport.trim()
        val isStdio = normalizedTransport == MCP_TRANSPORT_STDIO
        return LyfclawMcpServer(
            name = name.trim(),
            transport = normalizedTransport,
            url = if (isStdio) "" else url.trim(),
            command = if (isStdio) command.trim() else "",
            timeoutSeconds = timeoutSeconds.trim().toIntOrNull() ?: 0,
        )
    }

    fun withTransport(nextTransport: String): McpFormState {
        val isStdio = nextTransport == MCP_TRANSPORT_STDIO
        return copy(
            transport = nextTransport,
            url = if (isStdio) "" else url,
            command = if (isStdio) command else "",
        )
    }

    companion object {
        fun empty(limits: McpLimits): McpFormState = McpFormState(
            transport = limits.defaultTransport(),
            timeoutSeconds = limits.defaultTimeout().toString(),
        )

        fun fromServer(server: LyfclawMcpServer, limits: McpLimits): McpFormState =
            McpFormState(
                name = server.name,
                transport = server.transport.takeIf { it.isNotBlank() }
                    ?: limits.defaultTransport(),
                url = server.url,
                command = server.command,
                timeoutSeconds = server.timeoutSeconds.takeIf { it > 0 }?.toString()
                    ?: limits.defaultTimeout().toString(),
            )
    }
}

/** Field-level validation codes, mapped to localized strings by the page. */
enum class McpValidationError {
    NAME_INVALID,
    NAME_RESERVED,
    NAME_BASELINE,
    NAME_DUPLICATE,
    TRANSPORT_INVALID,
    TIMEOUT_INVALID,
    COMMAND_REQUIRED,
    URL_INVALID,
    SERVER_LIMIT,
}

data class McpFormErrors(
    val name: McpValidationError? = null,
    val transport: McpValidationError? = null,
    val timeout: McpValidationError? = null,
    val url: McpValidationError? = null,
    val command: McpValidationError? = null,
    val general: McpValidationError? = null,
) {
    val first: McpValidationError?
        get() = name ?: transport ?: timeout ?: url ?: command ?: general

    val isValid: Boolean
        get() = first == null
}

fun validateMcpForm(
    form: McpFormState,
    limits: McpLimits,
    servers: List<LyfclawMcpServer>,
    baselineNames: List<String> = emptyList(),
    originalName: String? = null,
    disabledNames: List<String> = emptyList(),
): McpFormErrors {
    val name = form.name.trim()
    val baseline = (baselineNames + servers
        .filter { it.source == MCP_SOURCE_PLATFORM }
        .map { it.name })
        .toSet()
    val duplicate = servers.any { it.name == name && it.name != originalName }
    val nameError = when {
        !mcpNamePattern.matches(name) -> McpValidationError.NAME_INVALID
        limits.reservedNamePrefix.isNotEmpty() && name.startsWith(limits.reservedNamePrefix) ->
            McpValidationError.NAME_RESERVED
        name in baseline -> McpValidationError.NAME_BASELINE
        duplicate -> McpValidationError.NAME_DUPLICATE
        else -> null
    }

    val transport = form.transport.trim()
    val transportError = if (transport in limits.allowedTransports) {
        null
    } else {
        McpValidationError.TRANSPORT_INVALID
    }
    val timeout = form.timeoutSeconds.trim().toIntOrNull()
    val timeoutError = if (timeout != null && timeout in limits.timeoutMin..limits.timeoutMax) {
        null
    } else {
        McpValidationError.TIMEOUT_INVALID
    }
    val commandError = if (transport == MCP_TRANSPORT_STDIO && form.command.trim().isEmpty()) {
        McpValidationError.COMMAND_REQUIRED
    } else {
        null
    }
    val urlError = if (
        transport != MCP_TRANSPORT_STDIO &&
        !form.url.trim().lowercase().startsWith("http://") &&
        !form.url.trim().lowercase().startsWith("https://")
    ) {
        McpValidationError.URL_INVALID
    } else {
        null
    }
    val activeServerCount = activeMcpServerCount(servers, disabledNames)
    val generalError = if (
        originalName == null && activeServerCount + 1 > limits.maxServersPerBot
    ) {
        McpValidationError.SERVER_LIMIT
    } else {
        null
    }
    return McpFormErrors(
        name = nameError,
        transport = transportError,
        timeout = timeoutError,
        url = urlError,
        command = commandError,
        general = generalError,
    )
}

/**
 * Disabled platform baseline entries are absent from the effective server list, but they must
 * stay visible so the page can offer "restore platform default". Synthesize only missing rows.
 */
fun visibleMcpServers(
    servers: List<LyfclawMcpServer>,
    baselineNames: List<String>,
    disabledNames: List<String>,
): List<LyfclawMcpServer> {
    val activeNames = servers.mapTo(mutableSetOf()) { it.name }
    val disabled = disabledNames.toSet()
    val synthesized = baselineNames.asSequence()
        .filter { it in disabled && it !in activeNames }
        .map { LyfclawMcpServer(name = it, source = MCP_SOURCE_PLATFORM) }
    return (servers.asSequence() + synthesized)
        .sortedBy { it.name }
        .toList()
}

/** Effective count used by the per-bot limit; disabled baseline rows do not consume slots. */
fun activeMcpServerCount(
    servers: List<LyfclawMcpServer>,
    disabledNames: List<String>,
): Int {
    val disabled = disabledNames.toSet()
    return servers.count { it.name !in disabled }
}

fun McpLimits.defaultTransport(): String =
    MCP_TRANSPORT_STDIO.takeIf { it in allowedTransports }
        ?: allowedTransports.firstOrNull()
        ?: MCP_TRANSPORT_STDIO

private fun McpLimits.defaultTimeout(): Int =
    MCP_DEFAULT_TIMEOUT_SECONDS.coerceIn(timeoutMin, timeoutMax)

private fun JsonObject.stringList(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

private fun JsonObject.stringValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.intValue(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun kotlinx.serialization.json.JsonElement.primitiveInt(): Int? =
    (this as? JsonPrimitive)?.intOrNull
