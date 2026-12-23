package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Live 全双工语音（voice-live P2）控制器状态机单测。
 *
 * WebRTC 引擎不可 JVM 单测——经 [LiveVoiceSessionApi] 注入 fake 会话，
 * 被测对象是 [LiveVoiceSessionController] 的编排语义：Connecting→Active、
 * 失败→Error 带文案、onError 掉线兜底、stop 幂等、静音仅在 Active 生效。
 * Controller 不依赖 Android 类型（会话经工厂注入），状态机可纯 JVM 覆盖。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveVoiceSessionStateTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** 可编程 fake 会话：可抛错 / 触发掉线回调。 */
    private class FakeSession(
        var startBehavior: suspend () -> Unit = {},
    ) : LiveVoiceSessionApi {
        var muted = false
        var speaker = false
        var closed = false
        val sent = mutableListOf<String>()
        lateinit var onError: (String) -> Unit

        override suspend fun start(timeoutMs: Long) = startBehavior()

        override fun setMicMuted(muted: Boolean) {
            this.muted = muted
        }

        override fun setSpeakerOn(on: Boolean) {
            speaker = on
        }

        override fun sendEvent(text: String): Boolean {
            sent.add(text)
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private fun controller(fake: FakeSession): LiveVoiceSessionController =
        LiveVoiceSessionController(
            scope = kotlinx.coroutines.CoroutineScope(dispatcher),
            sessionFactory = { onError ->
                fake.onError = onError
                fake
            },
        )

    @Test
    fun `idle by default`() {
        val controller = controller(FakeSession())
        assertEquals(LiveVoiceSessionController.Phase.Idle, controller.phase)
        assertFalse(controller.inSession)
        assertNull(controller.errorMessage)
    }

    @Test
    fun `successful start reaches active`() = runTest(dispatcher) {
        val fake = FakeSession()
        val controller = controller(fake)
        controller.start()
        advanceUntilIdle()
        assertEquals(LiveVoiceSessionController.Phase.Active, controller.phase)
        assertTrue(controller.inSession)
    }

    @Test
    fun `failing start lands on error with message`() = runTest(dispatcher) {
        val fake = FakeSession(startBehavior = { throw IllegalStateException("no live provider") })
        val controller = controller(fake)
        controller.start()
        advanceUntilIdle()
        assertEquals(LiveVoiceSessionController.Phase.Error, controller.phase)
        assertEquals("no live provider", controller.errorMessage)
        assertFalse(controller.inSession)
    }

    @Test
    fun `onError during active call lands on error`() = runTest(dispatcher) {
        val fake = FakeSession()
        val controller = controller(fake)
        controller.start()
        advanceUntilIdle()
        assertEquals(LiveVoiceSessionController.Phase.Active, controller.phase)

        fake.onError("ICE disconnected")
        assertEquals(LiveVoiceSessionController.Phase.Error, controller.phase)
        assertEquals("ICE disconnected", controller.errorMessage)
    }

    @Test
    fun `stop closes session and is idempotent`() = runTest(dispatcher) {
        val fake = FakeSession()
        val controller = controller(fake)
        controller.start()
        advanceUntilIdle()
        controller.stop()
        controller.stop()
        assertEquals(LiveVoiceSessionController.Phase.Idle, controller.phase)
        assertTrue(fake.closed)
    }

    @Test
    fun `error dismissed returns to idle`() = runTest(dispatcher) {
        val fake = FakeSession(startBehavior = { error("boom") })
        val controller = controller(fake)
        controller.start()
        advanceUntilIdle()
        controller.dismissError()
        assertEquals(LiveVoiceSessionController.Phase.Idle, controller.phase)
        assertNull(controller.errorMessage)
    }

    @Test
    fun `toggle mute only in active`() = runTest(dispatcher) {
        val fake = FakeSession()
        val controller = controller(fake)

        controller.toggleMute() // Idle 态：忽略
        assertFalse(controller.micMuted)

        controller.start()
        advanceUntilIdle()
        controller.toggleMute()
        assertTrue(controller.micMuted)
        assertTrue("静音要传导到会话", fake.muted)
        controller.toggleMute()
        assertFalse(controller.micMuted)
    }

    @Test
    fun `toggle speaker only in active`() = runTest(dispatcher) {
        val fake = FakeSession()
        val controller = controller(fake)

        controller.toggleSpeaker() // Idle 态：忽略
        assertFalse(controller.speakerOn)

        controller.start()
        advanceUntilIdle()
        controller.toggleSpeaker()
        assertTrue(controller.speakerOn)
        assertTrue("扬声器切换要传导到会话", fake.speaker)
        controller.toggleSpeaker()
        assertFalse(controller.speakerOn)
        assertFalse(fake.speaker)

        controller.stop()
        assertFalse(controller.speakerOn)
    }
}
