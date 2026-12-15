package me.rerere.rikkahub.data.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * 端上听写识别器（对齐 openclaw ChatDictation 的本地识别路径）。
 *
 * - API 31+ 且端上识别可用：`createOnDeviceSpeechRecognizer`（尽量不出端）；
 * - 否则回退系统识别器，并带 `EXTRA_PREFER_OFFLINE` 尽量离线。
 *
 * 每次 [start] 新建一个 [SpeechRecognizer]，会话结束/取消即销毁，
 * 避免同一实例跨会话串回调。所有方法在主线程调用（Compose 点击/dispose）。
 */
class AndroidChatDictationRecognizer(
    context: Context,
    private val languageTag: String = context.resources.configuration.locales[0].toLanguageTag(),
) : ChatDictationRecognizer {
    private val appContext: Context = context.applicationContext

    private var speechRecognizer: SpeechRecognizer? = null
    private var session = 0

    override fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
        release()
        val sessionId = session
        val recognizer = createRecognizer() ?: run {
            onEvent(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoRecognizer))
            return
        }
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (sessionId == session) onEvent(ChatDictationRecognitionEvent.Ready)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (sessionId == session) onEvent(ChatDictationRecognitionEvent.EndOfSpeech)
            }

            override fun onError(error: Int) {
                if (sessionId != session) return
                onEvent(ChatDictationRecognitionEvent.Failed(mapError(error)))
                destroySession(sessionId)
            }

            override fun onResults(results: Bundle?) {
                if (sessionId != session) return
                onEvent(ChatDictationRecognitionEvent.Final(bestResult(results)))
                destroySession(sessionId)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionId != session) return
                onEvent(ChatDictationRecognitionEvent.Partial(bestResult(partialResults)))
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        runCatching { recognizer.startListening(buildIntent()) }
            .onFailure {
                if (sessionId == session) {
                    onEvent(ChatDictationRecognitionEvent.Failed(ChatDictationFailure.NoRecognizer))
                    destroySession(sessionId)
                }
            }
    }

    override fun stop() {
        runCatching { speechRecognizer?.stopListening() }
    }

    override fun cancel() = release()

    override fun destroy() = release()

    private fun createRecognizer(): SpeechRecognizer? {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        return runCatching {
            if (onDevice) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
        }.getOrNull()
    }

    private fun buildIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    }

    private fun bestResult(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            .orEmpty()

    private fun release() {
        session++
        speechRecognizer?.let { runCatching { it.destroy() } }
        speechRecognizer = null
    }

    private fun destroySession(sessionId: Int) {
        if (sessionId != session) return
        release()
    }

    private fun mapError(error: Int): ChatDictationFailure = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_NETWORK -> ChatDictationFailure.Network

        SpeechRecognizer.ERROR_AUDIO -> ChatDictationFailure.Audio
        SpeechRecognizer.ERROR_SERVER -> ChatDictationFailure.Server

        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ChatDictationFailure.NoMatch

        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
        // ERROR_TOO_MANY_REQUESTS (API 31)
        10 -> ChatDictationFailure.Busy

        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> ChatDictationFailure.PermissionDenied

        // ERROR_LANGUAGE_NOT_SUPPORTED / ERROR_LANGUAGE_UNAVAILABLE (API 34)
        12,
        13 -> ChatDictationFailure.Unsupported

        else -> ChatDictationFailure.Unknown
    }
}
