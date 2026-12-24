package me.rerere.rikkahub.data.voice

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * GPT-Live 全双工语音会话控制器（voice-live-full-duplex P2/P4：`VoiceMode` 的 Live 分支）。
 *
 * 与阶梯式（录音→STT→文字轮次→TTS）**并存**的第四态：`Live` = WebRTC 直连
 * OpenAI Live 做实时对话；`Chained` = 既有阶梯链。本类只管 Live 会话的生命周期
 * 状态机，编排（转写→发送→播报）不在此——那是阶梯式的职责，不可混用。
 *
 * 状态机：`Idle →(start)→ Connecting →(ICE 连通)→ Active`，任何态可 `stop()`
 * 回 `Idle`；出错落 `Error`（文案可直接展示）后回 `Idle`。
 *
 * 会话经 [sessionFactory] 注入（真机传 WebRTC 实现 `LiveVoiceSession(context, …)`；
 * JVM 单测注入 fake）——Controller 不依赖 Android 类型，状态机语义可纯单测。
 */
@Stable
class LiveVoiceSessionController(
    private val scope: CoroutineScope,
    /** 每次拨号新建一条会话（WebRTC 语义：一次实例只 start 一次）。 */
    private val sessionFactory: (onError: (String) -> Unit) -> LiveVoiceSessionApi,
    /** 委托桥工厂（P3：null = 不接委托，纯陪聊；真机接线见 ChatPage）。 */
    private val delegateBridgeFactory: (() -> LiveVoiceDelegateBridge?)? = null,
    /**
     * 需要委托桥时的会话归属参数（callId 之前的 open payload：conversation/bot）。
     * 由 start 时读取——controller 不感知会话模型。
     */
    private val delegateContextProvider: (() -> Pair<String, String>)? = null,
) {
    /** Live 会话阶段。 */
    enum class Phase { Idle, Connecting, Active, Error }

    var phase by mutableStateOf(Phase.Idle)
        private set

    /** Error 态的错误文案（进入非 Error 态即清空）。 */
    var errorMessage by mutableStateOf<String?>(null)
        private set

    /** 麦克风静音（Active 通话中的一键闭麦）。 */
    var micMuted by mutableStateOf(false)
        private set

    /** 音频输出路由（true = 扬声器外放，false = 听筒；默认听筒）。 */
    var speakerOn by mutableStateOf(false)
        private set

    /** 对方（Live 模型）播放电平（0..1 平滑包络；近端说话的 Listening 判定靠它）。 */
    var remoteLevel by mutableStateOf(0f)
        private set

    /** 播放静默阈值：低于它视为对方未在说话（Listening 态判定）。 */
    private var lastRemoteActiveAtMs = 0L

    /** 服务端 state=thinking：断句后 Agent 处理中，UI 立即显示「思考中」而非等到出声。 */
    var remoteThinking by mutableStateOf(false)
        private set

    /**
     * 当前**波形相位**（四相可视化模型，见 [VoiceWavePhase]）：
     * Idle/Error → Idle；Connecting → Thinking；Active → 按远端电平分
     * Listening（对方静默，轮到我们） / Speaking（对方播放中，电平超阈 600ms 内）。
     */
    val wavePhase: VoiceWavePhase
        get() = when (phase) {
            Phase.Idle, Phase.Error -> VoiceWavePhase.Idle
            Phase.Connecting -> VoiceWavePhase.Thinking
            Phase.Active -> {
                // 电平持续高于阈值也视为 Speaking：LocalVoiceCallSession 在服务端
                // state=speaking 期间保持一个小电平（TTS 合成间隙不回落到 0），
                // 避免填充语播完后到正文音频到达之间 UI 闪回「聆听中」。
                val speaking = remoteLevel >= REMOTE_ACTIVE_LEVEL ||
                    System.currentTimeMillis() - lastRemoteActiveAtMs < REMOTE_HOLD_MS
                when {
                    speaking -> VoiceWavePhase.Speaking(remoteLevel)
                    remoteThinking -> VoiceWavePhase.Thinking
                    else -> VoiceWavePhase.Listening(remoteLevel)
                }
            }
        }

    private var session: LiveVoiceSessionApi? = null
    private var startJob: Job? = null
    private var delegateBridge: LiveVoiceDelegateBridge? = null

    /** 桥就绪前到达的 Live 事件（append-only，attach 时回放后清空）。 */
    private val bufferedEvents = ArrayDeque<String>()

    /** 会话是否在途（Connecting / Active 都算——stop 与 UI 判定用）。 */
    val inSession: Boolean
        get() = phase == Phase.Connecting || phase == Phase.Active

    /**
     * 拨起 Live 会话：SDP 交换 → ICE 连通 → Active。已在途时幂等忽略。
     *
     * 权限（RECORD_AUDIO）由调用方（UI 层）先行检查——与阶梯式录音同口径。
     */
    fun start() {
        if (inSession) return
        phase = Phase.Connecting
        errorMessage = null
        startJob = scope.launch {
            val s = sessionFactory { reason ->
                // 通话中掉线（ICE disconnected/failed）：等 start 协程外的这条
                // 回调兜底收尾，避免 Active 卡死在不可用链路上。
                if (phase == Phase.Active || phase == Phase.Connecting) {
                    errorMessage = reason
                    phase = Phase.Error
                }
            }
            session = s
            try {
                s.start()
                if (phase == Phase.Connecting) {
                    phase = Phase.Active
                    attachDelegateBridge(s)
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                fail("连接超时，请稍后重试")
            } catch (e: Exception) {
                fail(e.message ?: "连接失败")
            }
        }
    }

    /**
     * Active 后接委托桥（P3）：Live 事件 → WS voice_delegate 流 → 回填。
     * 桥不可用（未注入 / WS 未连）不致命——退化为纯陪聊。
     */
    private suspend fun attachDelegateBridge(s: LiveVoiceSessionApi) {
        val factory = delegateBridgeFactory ?: return
        val bridge = runCatching { factory() }.getOrNull() ?: return
        val (conversationId, botLabel) = delegateContextProvider?.invoke()
            ?: ("" to "")
        runCatching {
            bridge.start(
                conversationId = conversationId,
                botLabel = botLabel,
                sendToLive = { s.sendEvent(it) },
            )
        }.onSuccess {
            delegateBridge = bridge
            // 回放桥就绪前缓冲的事件（delegation.request 可能早到毫秒级）。
            while (bufferedEvents.isNotEmpty()) {
                bridge.onLiveEvent(bufferedEvents.removeFirst())
            }
        }.onFailure {
            // 委托面故障不杀通话——Live 内仍可纯对话。
            if (phase == Phase.Active) errorMessage = null
        }
    }

    /** 远端播放电平入口（session 的 onRemoteLevel 直通；驱动 Speaking 相）。 */
    fun onRemoteLevel(level: Float) {
        remoteLevel = level
        if (level >= REMOTE_ACTIVE_LEVEL) {
            lastRemoteActiveAtMs = System.currentTimeMillis()
        }
    }

    /** 服务端语音阶段帧（thinking/speaking/listening/barge_in）：thinking 驱动「思考中」态。 */
    fun onServerPhase(phase: String) {
        remoteThinking = phase == "thinking"
    }

    /** Live 事件入口（session.onEvent 直通）；桥未接时缓冲不丢。 */
    fun onLiveEvent(raw: String) {
        val bridge = delegateBridge
        if (bridge != null) {
            bridge.onLiveEvent(raw)
        } else if (inSession && bufferedEvents.size < MAX_BUFFERED_EVENTS) {
            bufferedEvents.addLast(raw)
        }
    }

    /** 挂断：取消在途拨号 / 释放会话，回 Idle（幂等）。 */
    fun stop() {
        startJob?.cancel()
        startJob = null
        delegateBridge?.stop()
        delegateBridge = null
        bufferedEvents.clear()
        session?.close()
        session = null
        micMuted = false
        speakerOn = false
        remoteLevel = 0f
        lastRemoteActiveAtMs = 0L
        remoteThinking = false
        phase = Phase.Idle
    }

    /** 切换麦克风静音（仅 Active 有意义；其余态静默忽略）。 */
    fun toggleMute() {
        if (phase != Phase.Active) return
        micMuted = !micMuted
        session?.setMicMuted(micMuted)
    }

    /** 切换听筒 / 扬声器（仅 Active 有意义；其余态静默忽略）。 */
    fun toggleSpeaker() {
        if (phase != Phase.Active) return
        speakerOn = !speakerOn
        session?.setSpeakerOn(speakerOn)
    }

    private fun fail(message: String) {
        stop()
        errorMessage = message
        phase = Phase.Error
    }

    /** 从 Error 态手工复位（UI「重试」/「关闭」按钮）。 */
    fun dismissError() {
        if (phase == Phase.Error) {
            phase = Phase.Idle
            errorMessage = null
        }
    }

    private companion object {
        /** 事件缓冲上限（桥持续不可用时防泄漏；超限丢最老的）。 */
        const val MAX_BUFFERED_EVENTS = 32

        /** 远端电平保持窗（ms）：超阈值刷新时间戳，600ms 无刷新回 Listening。 */
        const val REMOTE_HOLD_MS = 600L
        const val REMOTE_ACTIVE_LEVEL = 0.08f
    }
}
