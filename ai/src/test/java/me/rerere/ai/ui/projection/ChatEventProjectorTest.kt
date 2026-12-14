package me.rerere.ai.ui.projection

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatEventProjectorTest {
    private fun toolPart(callId: String, name: String = "bash", status: String = ToolPartStatus.OK) =
        UIMessagePart.Tool(
            toolCallId = callId,
            toolName = name,
            input = "{\"command\": \"ls\"}",
            output = listOf(UIMessagePart.Text("ok")),
            status = status,
            metadata = buildJsonObject { put("displayName", "执行命令") },
        )

    @Test
    fun `turn parts aggregate into single TurnRow with cards and content`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts(
            turnId = "node-1",
            parts = listOf(
                UIMessagePart.Reasoning(reasoning = "thinking"),
                toolPart("call-1"),
                UIMessagePart.Text("最终回复"),
            ),
        )
        val projection = projector.snapshot()
        assertEquals(1, projection.rows.size)
        val row = projection.rows.single() as ProjectionRow.TurnRow
        assertEquals("node-1", row.turnId)
        assertEquals(1, row.cards.size)
        assertEquals("call-1", row.cards.single().toolCallId)
        assertEquals(1, row.content.filterIsInstance<UIMessagePart.Text>().size)
        assertEquals("最终回复", row.content.filterIsInstance<UIMessagePart.Text>().single().text)
        assertTrue(row.isLive)
        assertEquals(2, row.content.size) // reasoning + text
    }

    @Test
    fun `same toolCallId across frames is idempotent no duplicate cards`() {
        val projector = ChatEventProjector()
        // node_update 每帧全量重建：running 帧 → ok 帧，toolCallId 相同
        val diff1 = projector.ingestTurnParts("node-1", listOf(toolPart("call-1", status = ToolPartStatus.RUNNING)))
        val diff2 = projector.ingestTurnParts("node-1", listOf(toolPart("call-1", status = ToolPartStatus.OK)))
        assertTrue(diff1.newCards.isNotEmpty())
        assertTrue(diff2.newCards.isEmpty()) // 状态迁移帧不新增卡
        assertEquals(1, projector.snapshot().rows.single().let { (it as ProjectionRow.TurnRow).cards.size })
    }

    @Test
    fun `unknown part type produces visible UnknownPart card not silent drop`() {
        val projector = ChatEventProjector()
        val diff = projector.ingestTurnParts(
            turnId = "node-1",
            parts = listOf(toolPart("call-1")),
            rawPartTypes = listOf("tool", "quantum_embed"),
        )
        assertEquals(listOf("quantum_embed"), diff.unknownPartTypes)
        val row = projector.snapshot().rows.single() as ProjectionRow.TurnRow
        assertEquals(2, row.cards.size)
        assertEquals(ToolCardStatus.UnknownPart, row.cards.last().status)
        assertEquals("quantum_embed", row.cards.last().displayName)
    }

    @Test
    fun `endTurn freezes turn and moves it before next turn`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1"), UIMessagePart.Text("答案")))
        projector.endTurn()

        // 新一轮（新 nodeId）到达：旧轮冻结、新轮 live
        projector.ingestTurnParts("node-2", listOf(toolPart("call-2")))
        val rows = projector.snapshot().rows
        assertEquals(2, rows.size)
        val first = rows[0] as ProjectionRow.TurnRow
        val second = rows[1] as ProjectionRow.TurnRow
        assertFalse(first.isLive)
        assertTrue(first.headline.isFinal)
        assertTrue(second.isLive)
        assertEquals("node-2", second.turnId)
        assertEquals("call-2", second.cards.single().toolCallId)
    }

    @Test
    fun `same node frame keeps single turn without refreezing`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1")))
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1"), toolPart("call-2")))
        val rows = projector.snapshot().rows
        assertEquals(1, rows.size) // 同 nodeId 不冻结
        assertEquals(2, (rows.single() as ProjectionRow.TurnRow).cards.size)
    }

    @Test
    fun `history rows pass through and precede live turn`() {
        val projector = ChatEventProjector()
        val historyMessage = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("后台轮回复")),
        )
        projector.appendHistory(historyMessage)
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1")))
        val rows = projector.snapshot().rows
        assertEquals(2, rows.size)
        val history = rows[0] as ProjectionRow.HistoryRow
        assertEquals(historyMessage, history.message)
        assertTrue(rows[1] is ProjectionRow.TurnRow)
    }

    @Test
    fun `speaker name recorded on turn row`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1")), speakerName = "Bot 甲")
        val row = projector.snapshot().rows.single() as ProjectionRow.TurnRow
        assertEquals("Bot 甲", row.speakerName)
    }

    @Test
    fun `expansion bump only touches version not data`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts("node-1", listOf(toolPart("call-1")))
        val before = projector.snapshot()
        val after = projector.bumpExpansion()
        assertEquals(before.rows, after.rows) // 行数据不变
        assertEquals(before.expansionVersion + 1L, after.expansionVersion)
    }

    @Test
    fun `running tool keeps headline live`() {
        val projector = ChatEventProjector()
        projector.ingestTurnParts(
            "node-1",
            listOf(
                toolPart("call-1", status = ToolPartStatus.FAILED),
                toolPart("call-2", status = ToolPartStatus.RUNNING)
            ),
        )
        val row = projector.snapshot().rows.single() as ProjectionRow.TurnRow
        assertFalse(row.headline.isFinal)
        assertTrue(row.headline.text.contains("正在"))
        // 失败卡在场
        assertEquals(ToolCardStatus.Failed, row.cards.first().status)
    }

    @Test
    fun `blank toolCallId historical tools appended in order`() {
        val projector = ChatEventProjector()
        // 旧快照可能无 toolCallId：不挤掉、顺序兜底
        val legacy = UIMessagePart.Tool(toolCallId = "", toolName = "search", input = "{}")
        val diff = projector.ingestTurnParts("node-1", listOf(legacy))
        assertEquals(1, diff.newCards.size)
        assertEquals(1, (projector.snapshot().rows.single() as ProjectionRow.TurnRow).cards.size)
    }
}
