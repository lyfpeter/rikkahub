package me.rerere.rikkahub.ui.pages.extensions.plugins

import me.rerere.rikkahub.service.LyfclawPlugin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyfclawPluginDisplayTest {
    private fun plugin(
        sourceDir: String,
        enabled: Boolean? = null,
        overridden: Boolean = false,
    ) = LyfclawPlugin(
        sourceDir = sourceDir,
        enabled = enabled,
        overridden = overridden,
    )

    @Test
    fun `display name takes the last segment of POSIX paths`() {
        assertEquals("plugin", displayName("/a/b/plugin"))
        assertEquals("plugin", displayName("/a/b/plugin/"))
        assertEquals("plugin", displayName("plugin"))
        assertEquals("plugin", displayName("  /a/b/plugin  "))
    }

    @Test
    fun `display name handles Windows separators and trailing separators`() {
        assertEquals("plugin", displayName("a\\b\\plugin\\"))
        assertEquals("plugin", displayName("C:\\plugins\\plugin"))
        assertEquals("plugin", displayName("C:/plugins\\plugin/"))
    }

    @Test
    fun `display name falls back for empty and root paths`() {
        assertEquals("", displayName(""))
        assertEquals("", displayName("   "))
        assertEquals("/", displayName("/"))
        assertEquals("\\", displayName("\\"))
    }

    @Test
    fun `effective enabled falls back to platform default only when null`() {
        assertTrue(effectiveEnabled(plugin("a", enabled = null)))
        assertTrue(effectiveEnabled(plugin("a", enabled = true)))
        assertFalse(effectiveEnabled(plugin("a", enabled = false)))
    }

    @Test
    fun `state label distinguishes null true and false`() {
        assertEquals(LyfclawPluginState.PlatformDefault, stateLabel(plugin("a", enabled = null)))
        assertEquals(LyfclawPluginState.Enabled, stateLabel(plugin("a", enabled = true)))
        assertEquals(LyfclawPluginState.Disabled, stateLabel(plugin("a", enabled = false)))
        assertEquals(
            LyfclawPluginState.Overridden,
            stateLabel(plugin("a", enabled = false, overridden = true)),
        )
    }

    @Test
    fun `query matches display name or full path case-insensitively`() {
        val target = plugin("/a/b/MyPlugin")
        assertTrue(matchesQuery(target, "myplugin"))
        assertTrue(matchesQuery(target, "/a/b/"))
        assertTrue(matchesQuery(target, "  B/  "))
        assertFalse(matchesQuery(target, "missing"))
        assertTrue(matchesQuery(target, ""))
        assertTrue(matchesQuery(target, "   "))
    }
}
