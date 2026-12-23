package me.rerere.rikkahub.data.voice

import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.Stable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.math.sqrt

/**
 * Live 会话的最小接口（供 [LiveVoiceSessionController] 编排；测试注入 fake 用）。
 *
 * 抽出来的原因：WebRTC 引擎（PeerConnectionFactory）无法在 JVM 单测运行，
 * Controller 的状态机语义（Connecting/Active/Error/stop 幂等）靠注入本接口覆盖。
 */
interface LiveVoiceSessionApi : Closeable {
    /** 阻塞至 ICE 连通或失败（超时抛 [kotlinx.coroutines.TimeoutCancellationException]）。 */
    suspend fun start(timeoutMs: Long = 30_000L)

    /** 麦克风静音开关（true = 静音）。 */
    fun setMicMuted(muted: Boolean)

    /** 音频输出路由（true = 扬声器外放，false = 听筒）。 */
    fun setSpeakerOn(on: Boolean) {}

    /** 经 Live 事件通道回发文本（委托结果回填）；通道未开返回 false。 */
    fun sendEvent(text: String): Boolean
}

/**
 * GPT-Live 全双工语音的 WebRTC 会话（voice-live-full-duplex P2）。
 *
 * 数据面与 OpenAI Live **直连**（音频不经 lyfclaw 中转）；SDP 交换由
 * [sdpExchange] 回调经后端代理（`POST /api/tenant/voice/live/sdp`，key 不出后端）。
 *
 * 生命周期：`start()`（createOffer → 后端换 answer → setRemote → 等 ICE 完成）
 * → 通话中（音频自动收发）→ `close()`。**一次实例只 start 一次**，重拨请新建实例。
 *
 * P2 阶段纯陪聊（无 DataChannel 委托，Live session 由后端建为 client-delegation、
 * 委托不触发即纯对话）；P3 在此之上接 `oai-events` DataChannel。
 *
 * @param sdpExchange 把本端 SDP offer 交给后端换 SDP answer；抛异常 / 返回 null 即 Connect 失败。
 * @param onError 会话建立后链路断开（ICE disconnected/failed）时回调一次。
 */
@Stable
class LiveVoiceSession(
    context: Context,
    private val sdpExchange: suspend (String) -> String?,
    private val onError: ((String) -> Unit)? = null,
    /** Live 事件回调（DataChannel `oai-events` 的消息文本；P3 委托桥的数据源）。 */
    private val onEvent: ((String) -> Unit)? = null,
    /** 远端播放包络（0..1，平滑后；波形 Speaking 相电平）。 */
    private val onRemoteLevel: ((Float) -> Unit)? = null,
    private val iceServers: List<PeerConnection.IceServer> = listOf(
        // Live API 的 SDP 已含流媒体候选，标准 STUN 仅为本端候选兜底。
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
    ),
) : LiveVoiceSessionApi {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** WebRTC 的 OpenGL 上下文（硬件编解码；音频本可不用，但 factory 初始化要求非空）。 */
    private val eglBase: EglBase = EglBase.create()

    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var micTrack: AudioTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var eventsChannel: DataChannel? = null

    /** ICE 状态为 connected / completed 时完成——音频链路确立。 */
    private val connected = CompletableDeferred<Unit>()
    private var closed = false

    /**
     * 远端播放包络 sink（Speaking 相的真实电平）：10ms 帧算 RMS →
     * [SmoothLevelMeter] 平滑后经 [onRemoteLevel] 上抛（0..1）。
     */
    private val remoteLevelMeter = SmoothLevelMeter()
    private val remoteLevelSink = object : org.webrtc.AudioTrackSink {
        override fun onData(
            audioData: java.nio.ByteBuffer,
            bitsPerSample: Int,
            sampleRate: Int,
            numberOfChannels: Int,
            numberOfFrames: Int,
            totalFrames: Long,
        ) {
            val shorts = audioData.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var sum = 0.0
            val count = shorts.remaining()
            if (count == 0) return
            for (i in 0 until count) {
                val sample = shorts[i].toDouble()
                sum += sample * sample
            }
            val rms = sqrt(sum / count) / Short.MAX_VALUE
            onRemoteLevel?.invoke(remoteLevelMeter.update(rms.toFloat()))
        }
    }

    /**
     * 建立与 Live 模型的音频通道（阻塞至 ICE 连通或失败）。
     *
     * @param timeoutMs ICE 等待上限；超时抛 [kotlinx.coroutines.TimeoutCancellationException]。
     * @throws IllegalStateException SDP 交换失败（后端拒绝 / 无 key）或协商失败。
     */
    override suspend fun start(timeoutMs: Long) {
        try {
            withContext(Dispatchers.Main) {
                initFactory()
                createPeerConnection()
                addMicrophoneTrack()
                val offer = createOffer()
                val answer = withContext(Dispatchers.IO) { sdpExchange(offer) }
                    ?: throw IllegalStateException("Live SDP exchange returned no answer")
                setRemoteAnswer(answer)
                withTimeout(timeoutMs) { connected.await() }
            }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    // ── 装配（必须在主线程：PeerConnectionFactory 的要求） ────────────────

    private fun initFactory() {
        if (factory == null) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions(),
            )
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
                .createPeerConnectionFactory()
        }
    }

    private fun createPeerConnection() {
        val pcFactory = requireNotNull(factory) { "factory not initialized" }
        peerConnection = pcFactory.createPeerConnection(
            PeerConnection.RTCConfiguration(iceServers).apply {
                // 音频实时性优先：关闭自适应码率重传。
                enableCpuOveruseDetection = false
            },
            object : PeerConnection.Observer {
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED,
                        -> connected.complete(Unit)
                        PeerConnection.IceConnectionState.FAILED -> {
                            val msg = "ICE connection failed"
                            connected.completeExceptionally(IllegalStateException(msg))
                            onError?.invoke(msg)
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> onError?.invoke("ICE disconnected")
                        else -> Unit
                    }
                }

                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
                override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
                override fun onIceCandidate(candidate: IceCandidate?) = Unit
                override fun onAddStream(stream: MediaStream?) {
                    // 远端音频轨自动绑扬声器（WebRTC 内建音频设备模块）；顺手挂
                    // sink 取播放包络（波形 Speaking 相的真实电平来源）。
                    stream?.audioTracks?.firstOrNull()?.let { track ->
                        remoteAudioTrack = track
                        track.addSink(remoteLevelSink)
                    }
                }
                override fun onRemoveStream(stream: MediaStream?) = Unit
                override fun onDataChannel(channel: DataChannel?) {
                    // Live 侧事件通道（服务端协商建立）：文本消息原样上抛，语义解析在委托桥。
                    if (channel?.label() == EVENTS_CHANNEL_LABEL) {
                        eventsChannel = channel
                        channel.registerObserver(object : DataChannel.Observer {
                            override fun onBufferedAmountChange(previous: Long) = Unit
                            override fun onStateChange() = Unit
                            override fun onMessage(buffer: DataChannel.Buffer?) {
                                buffer?.data ?: return
                                val bytes = ByteArray(buffer.data.remaining())
                                buffer.data.get(bytes)
                                val text = String(bytes, Charsets.UTF_8)
                                // P0 spike 采集面：原始事件进 logcat（tag 过滤即得
                                // delegation schema 第一手样本，协议定稿依据）。
                                android.util.Log.d(TAG, "$EVENTS_CHANNEL_LABEL: $text")
                                onEvent?.invoke(text)
                            }
                        })
                    }
                }
                override fun onRenegotiationNeeded() = Unit
            },
        ) ?: throw IllegalStateException("createPeerConnection failed")
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun addMicrophoneTrack() {
        val pcFactory = requireNotNull(factory) { "factory not initialized" }
        audioSource = pcFactory.createAudioSource(MediaConstraints())
        micTrack = pcFactory.createAudioTrack(AUDIO_TRACK_ID, audioSource).also {
            peerConnection?.addTrack(it, listOf(STREAM_ID))
        }
    }

    // ── SDP 协商 ─────────────────────────────────────────────────────────

    private suspend fun createOffer(): String {
        val pc = requireNotNull(peerConnection) { "peerConnection not initialized" }
        val sdp = suspendCoroutine<SessionDescription> { cont ->
            pc.createOffer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    if (desc != null) {
                        cont.resume(desc)
                    } else {
                        cont.resumeWithException(IllegalStateException("createOffer returned null"))
                    }
                }

                override fun onCreateFailure(error: String?) =
                    cont.resumeWithException(IllegalStateException("createOffer failed: $error"))
            }, MediaConstraints())
        }
        suspendCoroutine<Unit> { cont ->
            pc.setLocalDescription(object : SdpObserverAdapter() {
                override fun onSetSuccess() = cont.resume(Unit)
                override fun onSetFailure(error: String?) =
                    cont.resumeWithException(IllegalStateException("setLocalDescription failed: $error"))
            }, sdp)
        }
        return sdp.description
    }

    private suspend fun setRemoteAnswer(answerSdp: String) {
        val pc = requireNotNull(peerConnection) { "peerConnection not initialized" }
        val answer = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        suspendCoroutine<Unit> { cont ->
            pc.setRemoteDescription(object : SdpObserverAdapter() {
                override fun onSetSuccess() = cont.resume(Unit)
                override fun onSetFailure(error: String?) =
                    cont.resumeWithException(IllegalStateException("setRemoteDescription failed: $error"))
            }, answer)
        }
    }

    /** 麦克风静音开关（true = 静音，上行保留轨只置零电平）。 */
    override fun setMicMuted(muted: Boolean) {
        micTrack?.setEnabled(!muted)
    }

    /** 音频输出路由（true = 扬声器外放，false = 听筒）。 */
    override fun setSpeakerOn(on: Boolean) {
        runCatching {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager?.isSpeakerphoneOn = on
        }
    }

    /** 经 Live 事件通道回发文本（委托结果回填）；通道未开 / 已关返回 false。 */
    override fun sendEvent(text: String): Boolean {
        val channel = eventsChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        return channel.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), false))
    }

    /** 释放全部资源；幂等。 */
    override fun close() {
        if (closed) return
        closed = true
        connected.cancel()
        remoteAudioTrack?.removeSink(remoteLevelSink)
        remoteAudioTrack = null
        eventsChannel?.unregisterObserver()
        eventsChannel?.close()
        eventsChannel = null
        micTrack?.dispose()
        micTrack = null
        audioSource?.dispose()
        audioSource = null
        peerConnection?.dispose()
        peerConnection = null
        factory?.dispose()
        factory = null
        eglBase.release()
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
    }

    private open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(p0: String?) = Unit
        override fun onSetFailure(p0: String?) = Unit
    }

    companion object {
        /** logcat tag（P0 spike 事件采集：`adb logcat -s LiveVoiceSession`）。 */
        const val TAG = "LiveVoiceSession"

        const val AUDIO_TRACK_ID = "lyfclaw_audio"
        const val STREAM_ID = "lyfclaw_stream"

        /** Live 事件的 DataChannel 标签（OpenAI Realtime 系约定俗成）。 */
        const val EVENTS_CHANNEL_LABEL = "oai-events"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 30_000L
    }
}
