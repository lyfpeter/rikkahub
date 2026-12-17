package me.rerere.rikkahub.ui.pages.stats

import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyfclawUsageDimensionTest {

    @Test
    fun `wire values match backend dimensions`() {
        assertEquals(
            listOf("model", "bot", "sender", "runtime"),
            LyfclawUsageDimension.entries.map { it.wireValue },
        )
    }

    @Test
    fun `each dimension maps to its ranking title`() {
        assertEquals(R.string.stats_page_by_model, LyfclawUsageDimension.MODEL.titleRes)
        assertEquals(R.string.lyfclaw_usage_by_bot, LyfclawUsageDimension.BOT.titleRes)
        assertEquals(R.string.lyfclaw_usage_by_sender, LyfclawUsageDimension.SENDER.titleRes)
        assertEquals(R.string.lyfclaw_usage_by_runtime, LyfclawUsageDimension.RUNTIME.titleRes)
    }

    @Test
    fun `model is the default ranking dimension`() {
        assertEquals("model", LyfclawUsageDimension.MODEL.wireValue)
    }

    @Test
    fun `null cache ratio stays unavailable while zero is a real ratio`() {
        assertNull(formatCacheHitRatio(null))
        assertEquals("0.0%", formatCacheHitRatio(0.0))
        assertEquals("25.0%", formatCacheHitRatio(0.25))
    }
}
