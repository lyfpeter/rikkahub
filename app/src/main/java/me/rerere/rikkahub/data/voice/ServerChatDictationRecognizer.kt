package me.rerere.rikkahub.data.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 后端回退听写识别器：本地只录音，停止后把 WAV 交给后端转写（`/voice/stt`），
 * 结果以 [ChatDictationRecognitionEvent.Final] 送回，由控制器追加进输入框。
 *
 * 用于端上 `SpeechRecognizer` 不可用 / 服务不可达的设备（见
 * [FallbackChatDictationRecognizer]）。没有 partial 结果，状态行停留在「聆听中」，
 * 停止后进入「正在识别」。
 *
 * [scope] 必须是 Main 绑定的协程作用域（事件回调会落到 Compose 输入框状态）。
 */
class ServerChatDictationRecognizer(
    private val recorder: ChatDictationAudioRecorder,
    private val transcribe: suspend (File) -> String,
    private val scope: CoroutineScope,
    private val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ChatDictationRecognizer {
    // 会话代际：cancel 后迟到的事件/结果一律丢弃
    private var session = 0
    private var recording = false
    private var stopping = false
    private var currentSink: ((ChatDictationRecognitionEvent) -> Unit)? = null
    private var startJob: Job? = null
    private var listenJob: Job? = null
    private var finishJob: Job? = null

    override fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
        cancelSession()
        val sessionId = ++session
        currentSink = onEvent
        startJob = scope.launch {
            if (!startRecorderWithRetry(sessionId)) {
                emit(sessionId, ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Audio))
                return@launch
            }
            recording = true
            emit(sessionId, ChatDictationRecognitionEvent.Ready)
            listenJob = scope.launch {
                delay(maxDurationMs)
                if (sessionId == session) stopSession(sessionId)
            }
        }
    }

    override fun stop() {
        if (stopping || !recording) return
        val sessionId = session
        stopSession(sessionId)
    }

    private fun stopSession(sessionId: Int) {
        if (stopping || !recording || sessionId != session) return
        stopping = true
        recording = false
        listenJob?.cancel()
        listenJob = null
        finishJob = scope.launch {
            var file: File? = null
            try {
                file = runCatching { recorder.stopRecording() }.getOrNull()
                if (file == null) {
                    emit(sessionId, ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch))
                    return@launch
                }
                val text = withContext(ioDispatcher) { transcribe(file) }
                if (text.isBlank()) {
                    emit(sessionId, ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoMatch))
                } else {
                    emit(sessionId, ChatDictationRecognitionEvent.Final(text))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(sessionId, ChatDictationRecognitionEvent.Failed(ChatDictationFailure.Backend))
            } finally {
                file?.delete()
            }
        }
    }

    override fun cancel() = cancelSession()

    override fun destroy() {
        cancelSession()
        recorder.release()
    }

    /** 暂停/重启会话：代际递增、取消在飞任务、同步释放麦克风。 */
    private fun cancelSession() {
        session++
        startJob?.cancel()
        startJob = null
        listenJob?.cancel()
        listenJob = null
        finishJob?.cancel()
        finishJob = null
        recording = false
        stopping = false
        currentSink = null
        recorder.release()
    }

    /**
     * 打开录音器；首次失败时延迟重试一次——端上识别器刚 destroy 时麦克风可能尚未释放，
     * 直接打开 `AudioRecord` 会失败。
     */
    private suspend fun startRecorderWithRetry(sessionId: Int): Boolean {
        if (tryStartRecorder()) return true
        delay(RETRY_DELAY_MS)
        if (sessionId != session) return false
        return tryStartRecorder()
    }

    private fun tryStartRecorder(): Boolean = runCatching { recorder.start() }
        .onFailure { recorder.release() }
        .isSuccess

    private fun emit(sessionId: Int, event: ChatDictationRecognitionEvent) {
        if (sessionId != session) return
        currentSink?.invoke(event)
    }

    companion object {
        /** 单次回退听写上限：避免误触后无限录音/上传。 */
        const val DEFAULT_MAX_DURATION_MS = 60_000L

        private const val RETRY_DELAY_MS = 150L
    }
}
