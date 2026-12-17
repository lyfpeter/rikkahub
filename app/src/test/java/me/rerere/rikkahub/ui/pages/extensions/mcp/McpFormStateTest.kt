package me.rerere.rikkahub.ui.pages.extensions.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.service.LyfclawMcpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpFormStateTest {

    private val limits = McpLimits()

    private fun form(
        name: String = "my-server",
        transport: String = "sse",
        url: String = "https://example.com/mcp",
        command: String = "",
        timeout: String = "60",
    ) = McpFormState(
        name = name,
        transport = transport,
        url = url,
        command = command,
        timeoutSeconds = timeout,
    )

    private fun server(
        name: String,
        source: String = MCP_SOURCE_TENANT,
        transport: String = "sse",
        url: String = "https://example.com/mcp",
        command: String = "",
    ) = LyfclawMcpServer(
        name = name,
        transport = transport,
        url = url,
        command = command,
        timeoutSeconds = 60,
        source = source,
    )

    @Test
    fun `parses limits from response`() {
        val raw = buildJsonObject {
            put("allowed_transports", JsonArray(listOf(JsonPrimitive("sse"))))
            put("max_servers_per_bot", 3)
            put("timeout_seconds_range", JsonArray(listOf(JsonPrimitive(2), JsonPrimitive(9))))
            put("reserved_name_prefix", "x-")
        }

        val parsed = McpLimits.fromJson(raw)

        assertEquals(listOf("sse"), parsed.allowedTransports)
        assertEquals(3, parsed.maxServersPerBot)
        assertEquals(2, parsed.timeoutMin)
        assertEquals(9, parsed.timeoutMax)
        assertEquals("x-", parsed.reservedNamePrefix)
    }

    @Test
    fun `falls back per field when limits are missing or invalid`() {
        val raw = buildJsonObject {
            put("timeout_seconds_range", JsonArray(listOf(JsonPrimitive(10), JsonPrimitive(1))))
        }

        val parsed = McpLimits.fromJson(raw)

        assertEquals(listOf("streamable-http", "sse", "stdio"), parsed.allowedTransports)
        assertEquals(20, parsed.maxServersPerBot)
        assertEquals(1, parsed.timeoutMin)
        assertEquals(600, parsed.timeoutMax)
        assertEquals("lyfclaw-", parsed.reservedNamePrefix)
    }

    @Test
    fun `default form uses stdio and a valid timeout`() {
        val defaults = McpFormState.empty(limits)

        assertEquals("stdio", defaults.transport)
        assertEquals("60", defaults.timeoutSeconds)
    }

    @Test
    fun `from server fills omitted timeout with the range default`() {
        val state = McpFormState.fromServer(server("s1").copy(timeoutSeconds = 0), limits)

        assertEquals("60", state.timeoutSeconds)
        assertEquals("s1", state.name)
    }

    @Test
    fun `accepts valid stdio form`() {
        val errors = validateMcpForm(
            form = form(name = "local", transport = "stdio", url = "", command = "node server.js"),
            limits = limits,
            servers = emptyList(),
        )

        assertTrue(errors.isValid)
    }

    @Test
    fun `accepts sse and streamable http forms`() {
        for (transport in listOf("sse", "streamable-http")) {
            val errors = validateMcpForm(
                form = form(transport = transport, url = "http://example.com/mcp"),
                limits = limits,
                servers = emptyList(),
            )
            assertTrue("$transport should be valid: $errors", errors.isValid)
        }
    }

    @Test
    fun `rejects invalid and empty names`() {
        assertEquals(
            McpValidationError.NAME_INVALID,
            validateMcpForm(form(name = ""), limits, emptyList()).name,
        )
        assertEquals(
            McpValidationError.NAME_INVALID,
            validateMcpForm(form(name = "bad name"), limits, emptyList()).name,
        )
    }

    @Test
    fun `rejects reserved prefix`() {
        assertEquals(
            McpValidationError.NAME_RESERVED,
            validateMcpForm(form(name = "lyfclaw-local"), limits, emptyList()).name,
        )
    }

    @Test
    fun `rejects baseline name collision`() {
        assertEquals(
            McpValidationError.NAME_BASELINE,
            validateMcpForm(
                form = form(name = "base"),
                limits = limits,
                servers = listOf(server("base", source = MCP_SOURCE_PLATFORM)),
                baselineNames = listOf("base"),
            ).name,
        )
    }

    @Test
    fun `rejects duplicate tenant name`() {
        assertEquals(
            McpValidationError.NAME_DUPLICATE,
            validateMcpForm(
                form = form(name = "mine"),
                limits = limits,
                servers = listOf(server("mine")),
            ).name,
        )
    }

    @Test
    fun `editing the same tenant name is not a duplicate`() {
        val errors = validateMcpForm(
            form = form(name = "mine"),
            limits = limits,
            servers = listOf(server("mine")),
            originalName = "mine",
        )

        assertNull(errors.name)
    }

    @Test
    fun `rejects unsupported transport`() {
        assertEquals(
            McpValidationError.TRANSPORT_INVALID,
            validateMcpForm(form(transport = "grpc"), limits, emptyList()).transport,
        )
    }

    @Test
    fun `rejects timeout outside range and malformed timeout`() {
        for (timeout in listOf("0", "601", "abc", "")) {
            assertEquals(
                timeout,
                McpValidationError.TIMEOUT_INVALID,
                validateMcpForm(form(timeout = timeout), limits, emptyList()).timeout,
            )
        }
    }

    @Test
    fun `stdio requires command`() {
        assertEquals(
            McpValidationError.COMMAND_REQUIRED,
            validateMcpForm(
                form = form(transport = "stdio", url = "", command = " "),
                limits = limits,
                servers = emptyList(),
            ).command,
        )
    }

    @Test
    fun `http transports require http url`() {
        for (url in listOf("", "ftp://example.com/mcp", "example.com/mcp")) {
            assertEquals(
                url,
                McpValidationError.URL_INVALID,
                validateMcpForm(form(url = url), limits, emptyList()).url,
            )
        }
    }

    @Test
    fun `enforces server limit for new entries only`() {
        val full = (0 until limits.maxServersPerBot).map { server("s$it") }

        assertEquals(
            McpValidationError.SERVER_LIMIT,
            validateMcpForm(form(name = "new"), limits, full).general,
        )
        val editing = validateMcpForm(
            form = form(name = "s0"),
            limits = limits,
            servers = full,
            originalName = "s0",
        )
        assertTrue(editing.isValid)
        assertNull(editing.general)
        assertNull(editing.name)
    }

    @Test
    fun `disabled baseline rows stay visible for restore`() {
        val active = listOf(server("base-a", source = MCP_SOURCE_PLATFORM))
        val visible = visibleMcpServers(
            servers = active,
            baselineNames = listOf("base-a", "base-b"),
            disabledNames = listOf("base-b"),
        )

        assertEquals(listOf("base-a", "base-b"), visible.map { it.name })
        assertEquals(MCP_SOURCE_PLATFORM, visible.last().source)
    }

    @Test
    fun `disabled baseline does not consume the server limit`() {
        val active = (0 until limits.maxServersPerBot - 1).map { server("tenant-$it") }
        val full = active + server("base", source = MCP_SOURCE_PLATFORM)

        val errors = validateMcpForm(
            form = form(name = "new"),
            limits = limits,
            servers = full,
            baselineNames = listOf("base"),
            disabledNames = listOf("base"),
        )

        assertTrue(errors.isValid)
    }

    @Test
    fun `transport changes and payload only keep applicable fields`() {
        val sse = form(
            transport = "sse",
            url = "https://example.com/mcp",
            command = "must-clear",
        )
        val switched = sse.withTransport("stdio").copy(command = "node server.js")
        val stdioServer = switched.toServer()

        assertEquals("stdio", switched.transport)
        assertEquals("", switched.url)
        assertEquals("node server.js", stdioServer.command)
        assertEquals("", stdioServer.url)

        val httpServer = sse.toServer()
        assertEquals("https://example.com/mcp", httpServer.url)
        assertEquals("", httpServer.command)
    }
}
