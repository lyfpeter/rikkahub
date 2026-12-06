package me.rerere.rikkahub.ui.components.message

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolVerbGroupsTest {

    @Test
    fun `two groups are summarized`() {
        assertEquals("查了天气、跑了命令", summarizeToolsByVerb(listOf("weather", "bash")))
    }

    @Test
    fun `display names map to the same verb groups`() {
        assertEquals(
            "查了天气、跑了命令",
            summarizeToolsByVerb(listOf("天气查询", "执行命令")),
        )
    }

    @Test
    fun `single group falls back to count copy`() {
        assertEquals("", summarizeToolsByVerb(listOf("weather")))
        assertEquals("", summarizeToolsByVerb(emptyList()))
    }

    @Test
    fun `same group dedups and keeps first occurrence order`() {
        assertEquals(
            "跑了命令、查了天气",
            summarizeToolsByVerb(listOf("bash", "code_exec", "weather")),
        )
    }

    @Test
    fun `unknown tools are ignored`() {
        assertEquals("", summarizeToolsByVerb(listOf("what_tool_is_this")))
    }
}
