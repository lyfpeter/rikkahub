package me.rerere.ai.ui.projection

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCardTest {
    @Test
    fun `fromPart projects six fields from execution part`() {
        val part = UIMessagePart.Tool(
            toolCallId = "call-1",
            toolName = "bash",
            input = "{\"command\": \"ls -la\"}",
            output = listOf(UIMessagePart.Text("total 0\ndrwxr-xr-x")),
            status = ToolPartStatus.OK,
            metadata = buildJsonObject { put("displayName", "执行命令") },
        )
        val card = ToolCard.fromPart(part)
        assertEquals("call-1", card.toolCallId)
        assertEquals("bash", card.toolName)
        assertEquals("执行命令", card.displayName)
        assertEquals(ToolCardStatus.Ok, card.status)
        assertEquals("{\"command\": \"ls -la\"}", card.inputPreview)
        assertEquals("total 0", card.outputPreview) // 取首个非空行
        assertTrue(card.hasDetail)
        assertFalse(card.isPendingApproval)
    }

    @Test
    fun `displayName falls back to toolName when metadata blank`() {
        val part = UIMessagePart.Tool(
            toolCallId = "call-2",
            toolName = "grep",
            input = "",
            output = emptyList(),
            status = ToolPartStatus.RUNNING,
        )
        val card = ToolCard.fromPart(part)
        assertEquals("grep", card.displayName)
        assertEquals(ToolCardStatus.Running, card.status)
        assertNull(card.outputPreview)
    }

    @Test
    fun `part status mapped to card status`() {
        fun card(status: String) = ToolCard.fromPart(
            UIMessagePart.Tool(toolCallId = "x", toolName = "t", input = "", status = status)
        )
        assertEquals(ToolCardStatus.Running, card(ToolPartStatus.RUNNING).status)
        assertEquals(ToolCardStatus.Ok, card(ToolPartStatus.OK).status)
        assertEquals(ToolCardStatus.Failed, card(ToolPartStatus.FAILED).status)
        assertEquals(ToolCardStatus.Interrupted, card(ToolPartStatus.INTERRUPTED).status)
        // 旧快照缺省 ok 兼容
        assertEquals(ToolCardStatus.Ok, card("whatever-unknown").status)
        assertTrue(ToolCardStatus.Ok.isTerminal)
        assertTrue(ToolCardStatus.Failed.isFailure)
    }

    @Test
    fun `preview truncates long single line`() {
        val long = "x".repeat(200)
        val card = ToolCard.fromPart(
            UIMessagePart.Tool(toolCallId = "x", toolName = "t", input = long)
        )
        assertEquals(ToolCard.PREVIEW_MAX_CHARS + 1, card.inputPreview.length)
        assertTrue(card.inputPreview.endsWith("…"))
    }

    @Test
    fun `pending approval surfaces on card`() {
        val part = UIMessagePart.Tool(
            toolCallId = "call-3",
            toolName = "bash",
            input = "{\"command\": \"rm -rf /\"}",
            output = emptyList(),
            approvalState = me.rerere.ai.ui.ToolApprovalState.Pending,
        )
        val card = ToolCard.fromPart(part)
        assertTrue(card.isPendingApproval)
    }

    @Test
    fun `unknown part type card is visible with raw type`() {
        val card = ToolCard.unknownPart("mystery_widget", 2)
        assertEquals(ToolCardStatus.UnknownPart, card.status)
        assertEquals("mystery_widget", card.displayName)
        assertEquals("unknown-2", card.toolCallId)
        assertFalse(card.status.isTerminal)
    }
}
