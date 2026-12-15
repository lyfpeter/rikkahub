package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 输入框本地听写（对齐 openclaw ChatDictation）：
 * 麦克风点击 → 端上 SpeechRecognizer 识别，partial 只用于展示，
 * final 才追加进输入框（由 [ChatDictationController.onFinalTranscript] 落）。
 *
 * 状态机与 Android 解耦（识别器经 [ChatDictationRecognizer] 注入），
 * 可纯 JVM 单测。
 */
enum class ChatDictationFailure {
    PermissionDenied,
    NoRecognizer,
    Unsupported,
    Busy,
    Audio,
    Network,
    Server,
    NoMatch,

    /** 端上识别不可用、回退到后端转写后仍失败（网络 / 未配置 STT / 服务端报错）。 */
    Backend,
    Unknown,
}

data class ChatDictationState(
    val phase: Phase = Phase.Idle,
    val partialText: String = "",
) {
    enum class Phase { Idle, Starting, Listening, Transcribing }

    val isActive: Boolean get() = phase != Phase.Idle
}

sealed interface ChatDictationRecognitionEvent {
    data object Ready : ChatDictationRecognitionEvent
    data class Partial(val text: String) : ChatDictationRecognitionEvent
    data class Final(val text: String) : ChatDictationRecognitionEvent
    data class Failed(val failure: ChatDictationFailure) : ChatDictationRecognitionEvent
    data object EndOfSpeech : ChatDictationRecognitionEvent
}

/** 识别器抽象：每次 [start] 开启一个会话，事件经回调送回。 */
interface ChatDictationRecognizer {
    fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit)
    fun stop()
    fun cancel()
    fun destroy()
}

class ChatDictationController(
    private val recognizer: ChatDictationRecognizer,
    private val onFinalTranscript: (String) -> Unit,
) {
    private val _state = MutableStateFlow(ChatDictationState())
    val state: StateFlow<ChatDictationState> = _state.asStateFlow()

    private val _failures = MutableSharedFlow<ChatDictationFailure>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val failures: SharedFlow<ChatDictationFailure> = _failures.asSharedFlow()

    // 会话代际：cancel/重启后旧会话的迟到回调一律丢弃
    private var generation = 0

    fun start() {
        if (_state.value.isActive) return
        val session = ++generation
        _state.value = ChatDictationState(ChatDictationState.Phase.Starting)
        recognizer.start { event ->
            if (session != generation) return@start
            handleEvent(event)
        }
    }

    /** 结束当前听写并等待 final 结果（点击麦克风 / 点击状态行停止）。 */
    fun stopAndFinalize() {
        when (_state.value.phase) {
            ChatDictationState.Phase.Listening -> {
                _state.value = _state.value.copy(phase = ChatDictationState.Phase.Transcribing)
                recognizer.stop()
            }

            ChatDictationState.Phase.Starting -> cancel()
            else -> Unit
        }
    }

    fun cancel() {
        generation++
        recognizer.cancel()
        _state.value = ChatDictationState()
    }

    fun destroy() {
        cancel()
        recognizer.destroy()
    }

    private fun handleEvent(event: ChatDictationRecognitionEvent) {
        val current = _state.value
        when (event) {
            ChatDictationRecognitionEvent.Ready -> {
                if (current.phase == ChatDictationState.Phase.Starting) {
                    _state.value = current.copy(phase = ChatDictationState.Phase.Listening)
                }
            }

            is ChatDictationRecognitionEvent.Partial -> {
                if (current.isActive) {
                    _state.value = current.copy(partialText = event.text)
                }
            }

            is ChatDictationRecognitionEvent.Final -> {
                if (!current.isActive) return
                commit(event.text)
                _state.value = ChatDictationState()
            }

            is ChatDictationRecognitionEvent.Failed -> {
                if (!current.isActive) return
                // 用户已点停止：识别器未回 final 就报错时，把已有 partial 当作结果提交
                if (current.phase == ChatDictationState.Phase.Transcribing) {
                    commit(current.partialText)
                }
                generation++
                _state.value = ChatDictationState()
                _failures.tryEmit(event.failure)
            }

            ChatDictationRecognitionEvent.EndOfSpeech -> Unit
        }
    }

    private fun commit(raw: String) {
        val text = raw.trim()
        if (text.isNotEmpty()) onFinalTranscript(text)
    }
}
