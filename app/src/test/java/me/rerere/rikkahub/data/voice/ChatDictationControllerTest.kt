package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDictationControllerTest {

    private class FakeRecognizer : ChatDictationRecognizer {
        var onEvent: ((ChatDictationRecognitionEvent) -> Unit)? = null
        var started = 0
        var stopped = 0
        var cancelled = 0
        var destroyed = 0

        override fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
            started++
            this.onEvent = onEvent
        }

        override fun stop() {
            stopped++
        }

        override fun cancel() {
            cancelled++
        }

        override fun destroy() {
            destroyed++
        }

        fun emit(event: ChatDictationRecognitionEvent) {
            onEvent?.invoke(event)
        }
    }

    private val recognizer = FakeRecognizer()
    private val committed = mutableListOf<String>()
    private val controller = ChatDictationController(recognizer) { committed += it }

    @Test
    fun `ready and partial update state but do not commit`() {
        controller.start()
        assertEquals(ChatDictationState.Phase.Starting, controller.state.value.phase)

        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        assertEquals(ChatDictationState.Phase.Listening, controller.state.value.phase)

        recognizer.emit(ChatDictationRecognitionEvent.Partial("你好"))
        assertEquals("你好", controller.state.value.partialText)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `final is committed once and resets to idle`() {
        controller.start()
        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        recognizer.emit(ChatDictationRecognitionEvent.Partial("你好"))
        recognizer.emit(ChatDictationRecognitionEvent.Final(" 你好，世界 "))

        assertEquals(listOf("你好，世界"), committed)
        assertEquals(ChatDictationState(), controller.state.value)

        // 迟到的重复 final 不再提交
        recognizer.emit(ChatDictationRecognitionEvent.Final("again"))
        assertEquals(1, committed.size)
    }

    @Test
    fun `stop finalizes through transcribing`() {
        controller.start()
        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        recognizer.emit(ChatDictationRecognitionEvent.Partial("hi"))

        controller.stopAndFinalize()
        assertEquals(1, recognizer.stopped)
        assertEquals(ChatDictationState.Phase.Transcribing, controller.state.value.phase)

        recognizer.emit(ChatDictationRecognitionEvent.Final("hi there"))
        assertEquals(listOf("hi there"), committed)
        assertEquals(ChatDictationState.Phase.Idle, controller.state.value.phase)
    }

    @Test
    fun `cancel discards late events from the old session`() {
        controller.start()
        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        controller.cancel()

        assertEquals(1, recognizer.cancelled)
        assertEquals(ChatDictationState.Phase.Idle, controller.state.value.phase)

        recognizer.emit(ChatDictationRecognitionEvent.Final("late"))
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `failure while transcribing commits existing partial`() = runTest {
        val failureDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            controller.failures.first()
        }

        controller.start()
        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        recognizer.emit(ChatDictationRecognitionEvent.Partial("partial text"))
        controller.stopAndFinalize()
        recognizer.emit(
            ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch)
        )

        assertEquals(listOf("partial text"), committed)
        assertEquals(ChatDictationFailure.NoMatch, failureDeferred.await())
        assertEquals(ChatDictationState.Phase.Idle, controller.state.value.phase)
    }

    @Test
    fun `failure while listening does not commit partial`() = runTest {
        val failureDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            controller.failures.first()
        }

        controller.start()
        recognizer.emit(ChatDictationRecognitionEvent.Ready)
        recognizer.emit(ChatDictationRecognitionEvent.Partial("partial text"))
        recognizer.emit(
            ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Network)
        )

        assertTrue(committed.isEmpty())
        assertEquals(ChatDictationFailure.Network, failureDeferred.await())
    }

    @Test
    fun `start while active is ignored`() {
        controller.start()
        controller.start()
        assertEquals(1, recognizer.started)
    }

    @Test
    fun `destroy cancels and destroys recognizer`() {
        controller.start()
        controller.destroy()

        assertEquals(1, recognizer.cancelled)
        assertEquals(1, recognizer.destroyed)
        assertEquals(ChatDictationState.Phase.Idle, controller.state.value.phase)
    }
}
