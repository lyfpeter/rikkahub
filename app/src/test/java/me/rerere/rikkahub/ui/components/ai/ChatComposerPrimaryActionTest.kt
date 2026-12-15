package me.rerere.rikkahub.ui.components.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatComposerPrimaryActionTest {

    @Test
    fun `empty idle composer shows talk`() {
        assertEquals(
            ChatComposerPrimaryAction.Talk,
            resolveChatComposerPrimaryAction(
                talkActive = false,
                runActive = false,
                hasContent = false,
                voiceNoteActive = false,
            ),
        )
    }

    @Test
    fun `content shows send even while running`() {
        assertEquals(
            ChatComposerPrimaryAction.Send,
            resolveChatComposerPrimaryAction(
                talkActive = false,
                runActive = true,
                hasContent = true,
                voiceNoteActive = false,
            ),
        )
    }

    @Test
    fun `empty running composer shows stop`() {
        assertEquals(
            ChatComposerPrimaryAction.Stop,
            resolveChatComposerPrimaryAction(
                talkActive = false,
                runActive = true,
                hasContent = false,
                voiceNoteActive = false,
            ),
        )
    }

    @Test
    fun `talk active shows stop and wins over content`() {
        assertEquals(
            ChatComposerPrimaryAction.Stop,
            resolveChatComposerPrimaryAction(
                talkActive = true,
                runActive = false,
                hasContent = true,
                voiceNoteActive = false,
            ),
        )
    }

    @Test
    fun `voice note recording hides primary action`() {
        assertEquals(
            ChatComposerPrimaryAction.None,
            resolveChatComposerPrimaryAction(
                talkActive = true,
                runActive = true,
                hasContent = true,
                voiceNoteActive = true,
            ),
        )
    }
}
