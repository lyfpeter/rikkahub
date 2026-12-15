package me.rerere.rikkahub.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackChatDictationRecognizerTest {
    /** 可手动驱动事件的假识别器。 */
    private class FakeRecognizer(
        var startEvent: ChatDictationRecognitionEvent? = null,
    ) : ChatDictationRecognizer {
        var sink: ((ChatDictationRecognitionEvent) -> Unit)? = null
        var starts = 0
        var stops = 0
        var cancels = 0
        var destroys = 0

        override fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
            starts++
            sink = onEvent
            startEvent?.let(onEvent)
        }

        override fun stop() {
            stops++
        }

        override fun cancel() {
            cancels++
        }

        override fun destroy() {
            destroys++
        }

        fun emit(event: ChatDictationRecognitionEvent) {
            sink?.invoke(event)
        }
    }

    @Test
    fun `fallback-eligible failure before any result switches to server and swallows failure`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        var notices = 0
        val composite = FallbackChatDictationRecognizer(primary, fallback) { notices++ }
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Unknown))

        assertEquals(1, notices)
        assertEquals(1, primary.destroys)
        assertEquals(1, fallback.starts)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `real recognition failures are forwarded without switching`() {
        for (failure in listOf(
            ChatDictationFailure.PermissionDenied,
            ChatDictationFailure.Audio,
            ChatDictationFailure.NoMatch,
        )) {
            val primary = FakeRecognizer()
            val fallback = FakeRecognizer()
            val composite = FallbackChatDictationRecognizer(primary, fallback)
            val events = mutableListOf<ChatDictationRecognitionEvent>()

            composite.start { events.add(it) }
            primary.emit(ChatDictationRecognitionEvent.Failed(failure))

            assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Failed(failure)), events)
            assertEquals(0, fallback.starts)
            assertFalse(events.isEmpty())
        }
    }

    @Test
    fun `failure after partial results is not switched`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        primary.emit(ChatDictationRecognitionEvent.Partial("你"))
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Network))

        assertEquals(0, fallback.starts)
        assertTrue(events.contains(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Network)))
    }

    @Test
    fun `failure after user stop is not switched`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        composite.stop()
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Unsupported))

        assertEquals(1, primary.stops)
        assertEquals(0, fallback.starts)
    }

    @Test
    fun `late failure after final is dropped`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        primary.emit(ChatDictationRecognitionEvent.Final("你好"))
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Unknown))

        assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Final("你好")), events)
        assertEquals(0, fallback.starts)
    }

    @Test
    fun `subsequent sessions go straight to fallback after switching`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)

        composite.start {}
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoRecognizer))
        fallback.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch))

        val events = mutableListOf<ChatDictationRecognitionEvent>()
        composite.start { events.add(it) }

        assertEquals(1, primary.starts)
        assertEquals(2, fallback.starts)
    }

    @Test
    fun `fallback final is forwarded`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        primary.emit(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Unsupported))
        fallback.emit(ChatDictationRecognitionEvent.Final("服务端识别"))

        assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Final("服务端识别")), events)
    }

    @Test
    fun `cancel and destroy reach both recognizers`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)

        composite.start {}
        composite.cancel()
        composite.destroy()

        // destroy() 内部会再 cancel 一次，因此显式 cancel + destroy 各计一次
        assertEquals(2, primary.cancels)
        assertEquals(2, fallback.cancels)
        assertEquals(1, primary.destroys)
        assertEquals(1, fallback.destroys)
    }

    @Test
    fun `events from the old session are ignored after cancel`() {
        val primary = FakeRecognizer()
        val fallback = FakeRecognizer()
        val composite = FallbackChatDictationRecognizer(primary, fallback)
        val events = mutableListOf<ChatDictationRecognitionEvent>()

        composite.start { events.add(it) }
        val stale = primary.sink
        composite.cancel()
        stale?.invoke(ChatDictationRecognitionEvent.Partial("旧"))
        stale?.invoke(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Unknown))

        assertTrue(events.isEmpty())
        assertEquals(0, fallback.starts)
    }
}
