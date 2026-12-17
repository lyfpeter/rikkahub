package me.rerere.rikkahub.ui.components.message

import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMessageUsageTest {
    @Test
    fun `last usage drives context while total usage stays cumulative`() {
        val stats = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            usage = TokenUsage(promptTokens = 1_000, completionTokens = 300),
            lastUsage = TokenUsage(promptTokens = 400, completionTokens = 100, cachedTokens = 200),
            stepCount = 3,
        ).messageUsageStats()

        assertEquals(1_000, stats?.total?.promptTokens)
        assertEquals(400, stats?.lastUsage?.promptTokens)
        assertEquals(500, stats?.contextTokens)
        assertEquals(3, stats?.steps)
    }

    @Test
    fun `generation time is preferred over wall clock when available`() {
        val stats = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            usage = TokenUsage(promptTokens = 100, completionTokens = 50),
            generationTimeMs = 5_000,
            createdAt = LocalDateTime(2026, 12, 17, 10, 0, 0),
            finishedAt = LocalDateTime(2026, 12, 17, 10, 0, 20),
        ).messageUsageStats()

        assertEquals(5_000L, stats?.durationMillis)
        assertEquals(10f, stats?.tps!!, 0.001f)
    }

    @Test
    fun `legacy messages fall back to created to finished wall clock`() {
        val stats = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            usage = TokenUsage(promptTokens = 100, completionTokens = 100),
            createdAt = LocalDateTime(2026, 12, 17, 10, 0, 0),
            finishedAt = LocalDateTime(2026, 12, 17, 10, 0, 10),
        ).messageUsageStats()

        assertEquals(10_000L, stats?.durationMillis)
    }

    @Test
    fun `no usage means no stats`() {
        assertNull(
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = emptyList(),
                createdAt = LocalDateTime(2026, 12, 17, 10, 0, 0),
                finishedAt = LocalDateTime(2026, 12, 17, 10, 0, 10),
            ).messageUsageStats()
        )
    }

    @Test
    fun `missing step count defaults to one step`() {
        val stats = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            usage = TokenUsage(completionTokens = 1),
        ).messageUsageStats()

        assertEquals(1, stats?.steps)
    }
}
