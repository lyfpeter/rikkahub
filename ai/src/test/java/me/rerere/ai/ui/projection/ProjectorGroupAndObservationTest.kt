package me.rerere.ai.ui.projection

import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M3 批 4：群聊 Speaker 轮边界 + 未知 part 计数观测。 */
class ProjectorGroupAndObservationTest {
    private fun toolPart(callId: String, name: String = "bash") = UIMessagePart.Tool(
        toolCallId = callId,
        toolName = name,
        input = "{}",
        output = listOf(UIMessagePart.Text("ok")),
        status = ToolPartStatus.OK,
    )

    @Test
    fun `speaker turn boundary freezes previous speaker and tags new turn`() {
        val projector = ChatEventProjector(clock = { 10_000L })
        // 发言人甲：工具活动
        projector.ingestTurnParts("speaker-a", listOf(toolPart("c1")), speakerName = "Bot 甲")
        // 发言人乙到达：甲的 turn 冻结、乙开启新 live turn
        projector.ingestTurnParts("speaker-b", listOf(toolPart("c2"), toolPart("c3")), speakerName = "Bot 乙")
        val rows = projector.snapshot().rows
        assertEquals(2, rows.size)
        val first = rows[0] as ProjectionRow.TurnRow
        val second = rows[1] as ProjectionRow.TurnRow
        assertEquals("Bot 甲", first.speakerName)
        assertEquals("Bot 乙", second.speakerName)
        assertTrue(!first.isLive)
        assertTrue(second.isLive)
        assertEquals(2, second.cards.size)
    }

    @Test
    fun `endTurn freezes all speaker turns to final`() {
        val projector = ChatEventProjector(clock = { 10_000L })
        projector.ingestTurnParts("speaker-a", listOf(toolPart("c1")), speakerName = "甲")
        projector.ingestTurnParts("speaker-b", listOf(toolPart("c2")), speakerName = "乙")
        projector.endTurn()
        val rows = projector.snapshot().rows
        assertTrue(rows.all { (it as ProjectionRow.TurnRow).headline.isFinal })
    }

    @Test
    fun `unknown part type counts accumulate across turns`() {
        val projector = ChatEventProjector(clock = { 0L })
        projector.ingestTurnParts(
            "t1",
            listOf(toolPart("c1")),
            rawPartTypes = listOf("tool", "quantum_embed"),
        )
        // 下一轮又见同种未知 type + 新的另一种
        projector.ingestTurnParts(
            "t2",
            listOf(toolPart("c2")),
            rawPartTypes = listOf("tool", "quantum_embed", "holo_card"),
        )
        val counts = projector.unknownPartTypeCounts()
        assertEquals(2, counts["quantum_embed"])
        assertEquals(1, counts["holo_card"])
        assertEquals(null, counts["tool"]) // 已知 type 不计入
    }

    @Test
    fun `live turn keeps zero unknown counts until fed`() {
        val projector = ChatEventProjector(clock = { 0L })
        projector.ingestTurnParts("t1", listOf(toolPart("c1")))
        assertTrue(projector.unknownPartTypeCounts().isEmpty())
    }
}
