package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ServerChatDictationRecognizerTest {
    private class FakeRecorder(
        private var file: File? = null,
        var failStarts: Int = 0,
    ) : ChatDictationAudioRecorder {
        var starts = 0

        override fun start() {
            starts++
            if (failStarts > 0) {
                failStarts--
                throw IllegalStateException("mic busy")
            }
        }

        override suspend fun stopRecording(): File? = file

        override fun release() = Unit

        fun setFile(file: File?) {
            this.file = file
        }
    }

    private fun TestScope.recognizer(
        recorder: ChatDictationAudioRecorder,
        transcribe: suspend (File) -> String = { "你好" },
        maxDurationMs: Long = ServerChatDictationRecognizer.DEFAULT_MAX_DURATION_MS,
    ) = ServerChatDictationRecognizer(
        recorder = recorder,
        transcribe = transcribe,
        scope = this,
        maxDurationMs = maxDurationMs,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun tempWav(): File = File.createTempFile("dictation", ".wav").apply {
        writeBytes(ByteArray(16))
        deleteOnExit()
    }

    @Test
    fun `start emits ready and stop transcribes to final`() = runTest {
        val file = tempWav()
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(FakeRecorder(file))

        recognizer.start { events.add(it) }
        runCurrent()
        assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Ready), events)

        recognizer.stop()
        runCurrent()

        assertEquals(ChatDictationRecognitionEvent.Final("你好"), events.last())
        assertFalse("临时 WAV 应在转写后删除", file.exists())
    }

    @Test
    fun `blank transcript reports no match`() = runTest {
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(FakeRecorder(tempWav()), transcribe = { "  " })

        recognizer.start { events.add(it) }
        runCurrent()
        recognizer.stop()
        runCurrent()

        assertEquals(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch), events.last())
    }

    @Test
    fun `no audio reports no match`() = runTest {
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(FakeRecorder(file = null))

        recognizer.start { events.add(it) }
        runCurrent()
        recognizer.stop()
        runCurrent()

        assertEquals(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch), events.last())
    }

    @Test
    fun `transcribe failure reports backend`() = runTest {
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(
            FakeRecorder(tempWav()),
            transcribe = { throw IllegalStateException("stt not configured") },
        )

        recognizer.start { events.add(it) }
        runCurrent()
        recognizer.stop()
        runCurrent()

        assertEquals(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Backend), events.last())
    }

    @Test
    fun `cancel during transcription drops the late final and deletes the file`() = runTest {
        val gate = CompletableDeferred<String>()
        val file = tempWav()
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(FakeRecorder(file), transcribe = { gate.await() })

        recognizer.start { events.add(it) }
        runCurrent()
        recognizer.stop()
        runCurrent()

        recognizer.cancel()
        gate.complete("迟到")
        runCurrent()

        assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Ready), events)
        assertFalse(file.exists())
    }

    @Test
    fun `start retries once when the recorder is busy`() = runTest {
        val recorder = FakeRecorder(tempWav()).apply { failStarts = 1 }
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(recorder)

        recognizer.start { events.add(it) }
        runCurrent()
        advanceTimeBy(200)
        runCurrent()

        assertEquals(2, recorder.starts)
        assertEquals(listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Ready), events)
    }

    @Test
    fun `recorder failure after retry reports audio`() = runTest {
        val recorder = FakeRecorder(tempWav()).apply { failStarts = 2 }
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(recorder)

        recognizer.start { events.add(it) }
        runCurrent()
        advanceTimeBy(200)
        runCurrent()

        assertEquals(
            listOf<ChatDictationRecognitionEvent>(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Audio)),
            events,
        )
    }

    @Test
    fun `recording auto-stops at the duration cap`() = runTest {
        val events = mutableListOf<ChatDictationRecognitionEvent>()
        val recognizer = recognizer(FakeRecorder(tempWav()), maxDurationMs = 100L)

        recognizer.start { events.add(it) }
        runCurrent()
        advanceTimeBy(101)
        runCurrent()

        assertEquals(ChatDictationRecognitionEvent.Final("你好"), events.last())
        assertTrue(events.indexOf(ChatDictationRecognitionEvent.Ready) < events.size - 1)
    }
}
