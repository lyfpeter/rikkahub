package me.rerere.ai.ui.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityHeadlineTest {
    private fun card(name: String, status: ToolCardStatus = ToolCardStatus.Ok) = ToolCard(
        toolCallId = name,
        toolName = name,
        displayName = name,
        status = status,
        inputPreview = "",
        outputPreview = null,
        isPendingApproval = false,
        hasDetail = false,
    )

    @Test
    fun `empty cards shows thinking`() {
        val h = ActivityHeadline.fromCards(emptyList(), null)
        assertEquals("正在思考…", h.text)
        assertFalse(h.isFinal)
    }

    @Test
    fun `running card shows latest action with done count`() {
        val cards =
            listOf(
                card("read", ToolCardStatus.Ok),
                card("read", ToolCardStatus.Ok),
                card("grep", ToolCardStatus.Running)
            )
        val h = ActivityHeadline.fromCards(cards, latestDisplayName = "grep")
        assertEquals("正在grep…（已完成 2 步）", h.text)
        assertFalse(h.isFinal)
    }

    @Test
    fun `final headline aggregates tool frequencies`() {
        val cards = listOf(
            card("read"), card("read"), card("read"), card("read"), card("read"),
            card("grep"), card("grep"), card("grep"), card("grep"),
            card("bash"), card("bash"), card("bash"),
        )
        val h = ActivityHeadline.fromCards(cards, null)
        assertTrue(h.isFinal)
        assertEquals("完成 12 步：read×5 grep×4 bash×3", h.text)
    }

    @Test
    fun `final headline collapses beyond top three tools`() {
        val cards = (1..5).map { card("tool$it") }
        val h = ActivityHeadline.fromCards(cards, null)
        assertEquals("完成 5 步：tool1 tool2 tool3 +2", h.text)
    }

    @Test
    fun `failed steps counted in final headline`() {
        val cards = listOf(card("read"), card("bash", ToolCardStatus.Failed))
        val h = ActivityHeadline.fromCards(cards, null)
        assertEquals("完成 2 步：read bash · 失败 1", h.text)
    }
}
