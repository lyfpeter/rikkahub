package me.rerere.rikkahub.data.voice

/**
 * 端上识别失败时自动回退后端转写的组合识别器。
 *
 * 交互语义：先走 [primary]（`SpeechRecognizer`，可出 partial）；只有在**产生任何结果之前**
 * 端上就报错、且错误类型适合回退（设备无识别服务 / 服务不可达 / 语言包缺失等）时，
 * 静默切到 [fallback]（录音 → 后端 STT），后续会话直接用 fallback。
 *
 * 只要端上已经给出 partial/final，或用户已点停止，就不再切换——这些是真实识别结果，
 * 回退只会白录一段。
 */
class FallbackChatDictationRecognizer(
    private val primary: ChatDictationRecognizer,
    private val fallback: ChatDictationRecognizer,
    private val onFallbackToServer: () -> Unit = {},
) : ChatDictationRecognizer {
    // 会话代际：切换 / 取消后旧识别器的事件一律丢弃
    private var epoch = 0
    private var usingFallback = false
    private var primaryDisabled = false
    private var heardAny = false
    private var stopRequested = false
    private var sessionEnded = false

    override fun start(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
        stopRequested = false
        heardAny = false
        sessionEnded = false
        if (primaryDisabled) {
            startFallback(onEvent)
        } else {
            usingFallback = false
            val session = ++epoch
            primary.start { event -> handlePrimaryEvent(session, event, onEvent) }
        }
    }

    override fun stop() {
        if (sessionEnded) return
        stopRequested = true
        if (usingFallback) fallback.stop() else primary.stop()
    }

    override fun cancel() {
        epoch++
        sessionEnded = true
        usingFallback = false
        primary.cancel()
        fallback.cancel()
    }

    override fun destroy() {
        cancel()
        primary.destroy()
        fallback.destroy()
    }

    private fun handlePrimaryEvent(
        session: Int,
        event: ChatDictationRecognitionEvent,
        onEvent: (ChatDictationRecognitionEvent) -> Unit,
    ) {
        if (session != epoch || sessionEnded) return
        when (event) {
            is ChatDictationRecognitionEvent.Partial -> {
                heardAny = true
                onEvent(event)
            }

            is ChatDictationRecognitionEvent.Final -> {
                heardAny = true
                sessionEnded = true
                onEvent(event)
            }

            is ChatDictationRecognitionEvent.Failed -> {
                val supported = !heardAny && !stopRequested && event.failure.isFallbackEligible()
                if (supported) {
                    primaryDisabled = true
                    primary.destroy()
                    onFallbackToServer()
                    startFallback(onEvent)
                } else {
                    sessionEnded = true
                    onEvent(event)
                }
            }

            ChatDictationRecognitionEvent.Ready,
            ChatDictationRecognitionEvent.EndOfSpeech -> onEvent(event)
        }
    }

    private fun startFallback(onEvent: (ChatDictationRecognitionEvent) -> Unit) {
        usingFallback = true
        val session = ++epoch
        fallback.start { event ->
            if (session != epoch || sessionEnded) return@start
            when (event) {
                is ChatDictationRecognitionEvent.Final,
                is ChatDictationRecognitionEvent.Failed -> {
                    sessionEnded = true
                    onEvent(event)
                }

                is ChatDictationRecognitionEvent.Partial ->
                    onEvent(event)

                ChatDictationRecognitionEvent.Ready,
                ChatDictationRecognitionEvent.EndOfSpeech -> onEvent(event)
            }
        }
    }
}

/** 是否值得切到后端转写：这些错误说明端上识别器本身跑不起来。 */
internal fun ChatDictationFailure.isFallbackEligible(): Boolean = when (this) {
    ChatDictationFailure.NoRecognizer,
    ChatDictationFailure.Unsupported,
    ChatDictationFailure.Busy,
    ChatDictationFailure.Network,
    ChatDictationFailure.Server,
    ChatDictationFailure.Unknown -> true

    ChatDictationFailure.PermissionDenied,
    ChatDictationFailure.Audio,
    ChatDictationFailure.NoMatch,
    ChatDictationFailure.Backend -> false
}
