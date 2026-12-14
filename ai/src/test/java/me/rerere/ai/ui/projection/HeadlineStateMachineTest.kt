package me.rerere.ai.ui.projection

import me.rerere.ai.ui.ToolPartStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadlineStateMachineTest {
    private fun card(id: String, status: ToolCardStatus = ToolCardStatus.Ok) = ToolCard(
        toolCallId = id,
        toolName = id,
        displayName = id,
        status = status,
        inputPreview = "",
        outputPreview = null,
        isPendingApproval = false,
        hasDetail = false,
    )

    @Test
    fun `first card reveals immediately`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        assertTrue(sm.onCard(card("read"), nowMs = 0))
        assertEquals("read", sm.revealedCard()?.toolCallId)
    }

    @Test
    fun `card within threshold becomes candidate not revealed`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        // 阈值内到达：挂起不替换
        assertFalse(sm.onCard(card("grep"), nowMs = 500))
        assertEquals("read", sm.revealedCard()?.toolCallId)
        assertEquals("grep", sm.latest()?.toolCallId)
        assertTrue(sm.hasCandidate)
    }

    @Test
    fun `advance past threshold promotes candidate`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        sm.onCard(card("grep"), nowMs = 500)
        // 未到阈值：advance 无效果
        assertFalse(sm.advance(nowMs = 1000))
        assertEquals("read", sm.revealedCard()?.toolCallId)
        // 到点：candidate 转正
        assertTrue(sm.advance(nowMs = 1500))
        assertEquals("grep", sm.revealedCard()?.toolCallId)
        assertFalse(sm.hasCandidate)
    }

    @Test
    fun `card after threshold reveals directly`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        assertTrue(sm.onCard(card("bash"), nowMs = 2000))
        assertEquals("bash", sm.revealedCard()?.toolCallId)
    }

    @Test
    fun `failed card bypasses threshold immediately`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        // 阈值内但失败：直显不压制
        assertTrue(sm.onCard(card("bash", ToolCardStatus.Failed), nowMs = 100))
        assertEquals("bash", sm.revealedCard()?.toolCallId)
        assertFalse(sm.hasCandidate)
    }

    @Test
    fun `interrupted card also reveals immediately`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        assertTrue(sm.onCard(card("bash", ToolCardStatus.Interrupted), nowMs = 200))
        assertEquals("bash", sm.revealedCard()?.toolCallId)
    }

    @Test
    fun `turn end forces reveal of latest candidate`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        sm.onCard(card("grep"), nowMs = 500) // candidate 挂起
        assertTrue(sm.onTurnEnd(finalCard = null))
        assertEquals("grep", sm.revealedCard()?.toolCallId) // 强制转正
        assertTrue(sm.isLocked())
    }

    @Test
    fun `turn end with pending candidate preferred over final card`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        sm.onCard(card("grep"), nowMs = 500)
        sm.onTurnEnd(finalCard = card("text"))
        // candidate 比外部传入的 finalCard 更「新」
        assertEquals("grep", sm.revealedCard()?.toolCallId)
    }

    @Test
    fun `locked state ignores later cards and advance`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        sm.onCard(card("read"), nowMs = 0)
        sm.onTurnEnd(finalCard = null)
        // 终态锁定后：新卡/时钟推进不再改变
        sm.onCard(card("new"), nowMs = 10_000)
        sm.advance(nowMs = 20_000)
        assertEquals("read", sm.revealedCard()?.toolCallId)
        assertTrue(sm.isLocked())
    }

    @Test
    fun `empty turn end with no cards keeps silent`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        assertFalse(sm.onTurnEnd(finalCard = null))
        assertNull(sm.revealedCard())
    }

    @Test
    fun `history bypass shows last card regardless of rhythm`() {
        val sm = HeadlineStateMachine(revealMinMs = Long.MAX_VALUE / 2)
        sm.bypass(listOf(card("a"), card("b")))
        assertEquals("b", sm.revealedCard()?.toolCallId)
        assertTrue(sm.isLocked())
    }

    @Test
    fun `burst throughput - 30 cards in 1s yields bounded reveals`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        var reveals = 0
        // 每 33ms 一张卡，1 秒内 30 张（高频 read/grep 轮）
        repeat(30) { i ->
            if (sm.onCard(card("tool$i"), nowMs = (i * 33).toLong())) reveals++
            if (sm.advance(nowMs = (i * 33).toLong())) reveals++
        }
        // 首卡立即 + 后续全被节流：1 秒内 reveal ≤ 2 次（无走马灯）
        assertTrue("reveals=$reveals", reveals in 1..2)
        // 最新动作仍在 candidate 追踪
        assertEquals("tool29", sm.latest()?.toolCallId)
    }

    @Test
    fun `burst with failure reveals failures immediately`() {
        val sm = HeadlineStateMachine(revealMinMs = 1500)
        var reveals = 0
        repeat(30) { i ->
            val status = if (i == 15) ToolCardStatus.Failed else ToolCardStatus.Ok
            if (sm.onCard(card("tool$i", status), nowMs = (i * 33).toLong())) reveals++
        }
        // 首卡 + 失败卡 = 2 次（失败不压制）
        assertEquals(2, reveals)
        assertEquals("tool15", sm.revealedCard()?.toolCallId)
    }
}
