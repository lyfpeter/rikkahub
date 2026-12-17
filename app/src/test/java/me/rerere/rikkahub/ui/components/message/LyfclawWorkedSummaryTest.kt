package me.rerere.rikkahub.ui.components.message

import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Instant

class LyfclawWorkedSummaryTest {
    private fun tool(
        id: String = "tool",
        status: String = ToolPartStatus.OK,
        approvalState: ToolApprovalState = ToolApprovalState.Auto,
        startedAtMs: Long? = null,
        finishedAtMs: Long? = null,
    ) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = "bash",
        input = "{}",
        approvalState = approvalState,
        status = status,
        startedAt = startedAtMs?.let(Instant::fromEpochMilliseconds),
        finishedAt = finishedAtMs?.let(Instant::fromEpochMilliseconds),
    )

    private fun message(
        tools: List<UIMessagePart.Tool>,
        createdAt: LocalDateTime = LocalDateTime(2026, 12, 17, 10, 0, 0),
        finishedAt: LocalDateTime? = null,
    ) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = tools,
        createdAt = createdAt,
        finishedAt = finishedAt,
    )

    @Test
    fun `message wall clock wins over tool execution time`() {
        val stats = buildLyfclawWorkedStats(
            message(
                tools = listOf(tool(startedAtMs = 1_000, finishedAtMs = 6_000)),
                createdAt = LocalDateTime(2026, 12, 17, 10, 0, 0),
                finishedAt = LocalDateTime(2026, 12, 17, 10, 0, 12),
            )
        )

        assertEquals(12L, stats?.durationSeconds)
    }

    @Test
    fun `falls back to summed tool execution when message has no finish time`() {
        val stats = buildLyfclawWorkedStats(
            message(
                tools = listOf(
                    tool(id = "a", startedAtMs = 1_000, finishedAtMs = 4_000),
                    tool(id = "b", startedAtMs = 5_000, finishedAtMs = 6_000),
                ),
            )
        )

        assertEquals(4L, stats?.durationSeconds)
    }

    @Test
    fun `duration is null when neither message nor tools have usable times`() {
        val stats = buildLyfclawWorkedStats(
            message(
                tools = listOf(tool(startedAtMs = 5_000, finishedAtMs = 5_000)),
            )
        )

        assertNull(stats?.durationSeconds)
    }

    @Test
    fun `exception counts are mutually exclusive with priority denied then interrupted then failed`() {
        val stats = buildLyfclawWorkedStats(
            message(
                tools = listOf(
                    tool(
                        id = "denied",
                        status = ToolPartStatus.FAILED,
                        approvalState = ToolApprovalState.Denied(reason = "no"),
                    ),
                    tool(id = "interrupted", status = ToolPartStatus.INTERRUPTED),
                    tool(id = "failed", status = ToolPartStatus.FAILED),
                    tool(id = "ok", status = ToolPartStatus.OK),
                ),
            )
        )

        assertEquals(4, stats?.toolCount)
        assertEquals(1, stats?.denied)
        assertEquals(1, stats?.interrupted)
        assertEquals(1, stats?.failed)
    }

    @Test
    fun `pending approvals are not counted as exceptions`() {
        val stats = buildLyfclawWorkedStats(
            message(
                tools = listOf(
                    tool(approvalState = ToolApprovalState.Pending, status = ToolPartStatus.OK),
                ),
            )
        )

        assertEquals(0, stats?.denied)
        assertEquals(0, stats?.interrupted)
        assertEquals(0, stats?.failed)
    }

    @Test
    fun `messages without tool parts have no worked stats`() {
        assertNull(buildLyfclawWorkedStats(message(emptyList())))
    }
}
