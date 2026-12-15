package me.rerere.rikkahub.data.datastore

import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * VoiceMode（voice-live P2）DataStore 编解码健壮性：
 *
 * - 正常值 JSON 往返不丢；
 * - 序列化形制稳定（snake_case，与 PreferencesStore 存的字符串同源）。
 */
class VoiceModeSerializationTest {

    @Test
    fun `roundtrip preserves mode`() {
        VoiceMode.entries.forEach { mode ->
            val encoded = JsonInstant.encodeToString(mode)
            val decoded: VoiceMode = JsonInstant.decodeFromString(encoded)
            assertEquals(mode, decoded)
        }
    }

    @Test
    fun `serialized form uses snake_case names`() {
        assertEquals("\"chained\"", JsonInstant.encodeToString(VoiceMode.CHAINED))
        assertEquals("\"live\"", JsonInstant.encodeToString(VoiceMode.LIVE))
    }
}
