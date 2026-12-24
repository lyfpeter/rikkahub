package me.rerere.rikkahub.data.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.remote.normalizeLyfclawBaseUrl
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 本地实时语音通话会话（voice_call WS 流客户端实现）。
 *
 * 与 [LiveVoiceSession] 实现同一个 [LiveVoiceSessionApi] 接口，交给
 * [LiveVoiceSessionController] 统一管生命周期。数据面完全走 lyfclaw 后端的
 * `/ws` mux `voice_call` 流：客户端只采集 16kHz 麦克风 PCM 上行、播放服务端
 * 逐句 TTS 返回的音频；VAD 断句、STT、Agent、TTS 都在 lyfclaw 本地语音栈完成，
 * 不依赖 OpenAI GPT-Live / WebRTC，也不需要 OpenAI API key。
 *
 * 协议见后端 `harness/src/lyfclaw_harness/http/ws/voice_call.py`。
 */
class LocalVoiceCallSession(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val requireContext: () -> Pair<String, String>,
    private val conversationId: String,
    private val botLabel: String,
    private val onError: ((String) -> Unit)? = null,
    private val onRemoteLevel: ((Float) -> Unit)? = null,
    private val onServerPhase: ((String) -> Unit)? = null,
) : LiveVoiceSessionApi, Closeable {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** 通话音频焦点：让系统把本通话当作活跃通信音频，音量键控制通话音量。 */
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { }

    private var wsClient: LyfclawWsClient? = null
    private var streamId: String? = null

    @Volatile
    private var closed = false

    @Volatile
    private var running = false

    @Volatile
    private var micMuted = false

    /** 音频输出路由：默认 false = 听筒（与系统电话一致），用户可切换为扬声器。 */
    @Volatile
    private var speakerOn = false

    /**
     * 服务端当前是否处于「说话/处理中」（state phase=speaking）。
     * 收到 speaking 后保持「回复中」电平，直到 listening/barge_in 且播放队列清空；
     * 避免填充语播完到正文音频到达之间（TTS 合成中）电平掉 0 导致 UI 闪回「聆听中」。
     */
    @Volatile
    private var serverSpeaking = false

    /** 客户端本地打断累计（ms）与已触发打断的播放 generation（防重复发送）。 */
    private var bargeAccumMs = 0
    private var lastBargeGeneration = -1L

    // ── 录音 ──────────────────────────────────────────────────────────
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null

    // ── 播放 ──────────────────────────────────────────────────────────
    private data class AudioClip(
        val id: String,
        val mime: String,
        val bytes: ByteArray,
        val generation: Long,
    )

    private val playbackQueue = LinkedBlockingQueue<AudioClip>()
    private val playbackGeneration = AtomicLong(0)
    private val playerLock = Any()
    private var player: MediaPlayer? = null
    private var playbackThread: Thread? = null

    // 当前待收集的分片（onItem 在 WS 线程串行回调；与 close/interrupt 线程同步）
    private val audioLock = Any()
    private var currentAudioId: String? = null
    private var currentMime: String = "audio/wav"
    private var currentBuffer: ByteArrayOutputStream? = null

    override suspend fun start(timeoutMs: Long) {
        if (closed) throw IllegalStateException("本地语音通话会话已关闭")
        try {
            withTimeout(timeoutMs) {
                withContext(Dispatchers.IO) {
                    val (baseUrl, token) = requireContext()
                    val ws = LyfclawWsClient(
                        okHttpClient = okHttpClient,
                        requireContext = { normalizeLyfclawBaseUrl(baseUrl) to token },
                    )
                    ws.connect(timeoutMs)
                    wsClient = ws
                    val payload = buildJsonObject {
                        put("conversation_id", conversationId)
                        put("bot_label", botLabel)
                    }
                    streamId = ws.openStream("voice_call", payload) { item ->
                        handleItem(item)
                    }
                }
            }
            VoiceAudioRoute.apply(audioManager, speakerOn)
            requestAudioFocus()
            startCapture()
            VoiceAudioRoute.apply(audioManager, speakerOn)
            startPlaybackLoop()
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    override fun setMicMuted(muted: Boolean) {
        micMuted = muted
    }

    override fun setSpeakerOn(on: Boolean) {
        speakerOn = on
        applyAudioRoute()
    }

    private fun applyAudioRoute() {
        VoiceAudioRoute.apply(audioManager, speakerOn)
    }

    /** 本地协议不走 Live 事件通道；委托由服务端在 voice_call 流内直接完成。 */
    override fun sendEvent(text: String): Boolean = false

    override fun close() {
        if (closed) return
        closed = true
        running = false

        recordThread?.let { runCatching { it.join(500) } }
        recordThread = null
        audioRecord?.let { recorder ->
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        audioRecord = null

        interruptPlayback()
        playbackThread?.let { runCatching { it.join(500) } }
        playbackThread = null

        runCatching { streamId?.let { wsClient?.cancelStream(it) } }
        streamId = null
        runCatching { wsClient?.disconnect() }
        wsClient = null
        abandonAudioFocus()
        VoiceAudioRoute.reset(audioManager)
    }

    /** 请求通话音频焦点（API 26+ 用 AudioFocusRequest，低版本回退旧接口）。 */
    private fun requestAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN,
                )
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusListener)
            }
        }
    }

    // ── 采集 ──────────────────────────────────────────────────────────

    @SuppressLint("MissingPermission")
    private fun startCapture() {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = maxOf(minBuffer, CHUNK_BYTES * 2, 4096)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize * 2,
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }
        recorder.startRecording()
        audioRecord = recorder
        running = true
        recordThread = Thread({ recordLoop(recorder) }, "local-voice-record").apply {
            isDaemon = true
            start()
        }
    }

    private fun recordLoop(recorder: AudioRecord) {
        val buffer = ByteArray(CHUNK_BYTES) // 100ms @ 16kHz mono PCM16
        while (running && !closed) {
            val read = runCatching { recorder.read(buffer, 0, buffer.size) }.getOrDefault(-1)
            if (read <= 0) {
                if (read < 0) break
                continue
            }
            if (micMuted) continue
            maybeBargeIn(buffer, read)
            val ws = wsClient
            val sid = streamId
            if (ws == null || sid == null) continue
            val payload = buildJsonObject {
                put("kind", "audio")
                put("pcm", android.util.Base64.encodeToString(buffer.copyOf(read), android.util.Base64.NO_WRAP))
                put("sr", SAMPLE_RATE)
            }
            runCatching { ws.sendData(sid, payload.toString()) }
                .onFailure { reason -> if (!closed) onError?.invoke("语音连接已断开：${reason.message ?: "发送失败"}") }
        }
    }

    // ── 服务端事件 ────────────────────────────────────────────────────

    /**
     * 客户端本地打断：播放期间麦克风检测到本人持续说话，主动发 interrupt 帧。
     * 不依赖服务端能量检测（播放期服务端可能收不到/低估上行音频），保证可打断。
     * 扬声器外放时提高阈值，避免把播放回声误判为打断。
     */
    private fun maybeBargeIn(buffer: ByteArray, read: Int) {
        val playing = synchronized(playerLock) { player != null } || playbackQueue.isNotEmpty()
        if (!playing) {
            bargeAccumMs = 0
            return
        }
        val threshold = if (speakerOn) BARGE_LEVEL_SPEAKER else BARGE_LEVEL_EARPIECE
        if (pcmRms(buffer, read) < threshold) {
            bargeAccumMs = 0
            return
        }
        bargeAccumMs += (read * 1000L / (SAMPLE_RATE * 2)).toInt()
        val gen = playbackGeneration.get()
        if (bargeAccumMs >= BARGE_CONFIRM_MS && gen != lastBargeGeneration) {
            lastBargeGeneration = gen
            bargeAccumMs = 0
            val ws = wsClient ?: return
            val sid = streamId ?: return
            val frame = buildJsonObject { put("kind", "interrupt") }
            runCatching { ws.sendData(sid, frame.toString()) }
        }
    }

    /** PCM16 小端 buffer 的归一化 RMS（0..1）。 */
    private fun pcmRms(buffer: ByteArray, read: Int): Float {
        var sum = 0.0
        var n = 0
        var i = 0
        while (i + 1 < read) {
            val s = ((buffer[i].toInt() and 0xff) or (buffer[i + 1].toInt() shl 8)).toShort().toInt()
            val v = s / 32768.0
            sum += v * v
            n++
            i += 2
        }
        if (n == 0) return 0f
        return kotlin.math.sqrt(sum / n).toFloat()
    }

    private fun handleItem(item: JsonObject) {
        val kind = item["kind"]?.jsonPrimitive?.contentOrNull ?: return
        when (kind) {
            "interrupt" -> interruptPlayback()
            "state" -> {
                val phase = item["phase"]?.jsonPrimitive?.contentOrNull ?: return
                handleServerPhase(phase)
            }
            "audio_start" -> synchronized(audioLock) {
                currentAudioId = item["id"]?.jsonPrimitive?.contentOrNull
                currentMime = item["mime"]?.jsonPrimitive?.contentOrNull ?: "audio/wav"
                currentBuffer = ByteArrayOutputStream()
            }
            "audio" -> {
                val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return
                val encoded = item["data"]?.jsonPrimitive?.contentOrNull ?: return
                val bytes = runCatching {
                    android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                }.getOrNull() ?: return
                val last = item["last"]?.jsonPrimitive?.booleanOrNull == true
                synchronized(audioLock) {
                    if (id != currentAudioId) {
                        currentAudioId = id
                        currentBuffer = ByteArrayOutputStream()
                    }
                    val buf = currentBuffer ?: ByteArrayOutputStream().also { currentBuffer = it }
                    buf.write(bytes)
                    if (last) {
                        val clip = AudioClip(
                            id = id,
                            mime = currentMime,
                            bytes = buf.toByteArray(),
                            generation = playbackGeneration.get(),
                        )
                        currentBuffer = null
                        currentAudioId = null
                        playbackQueue.offer(clip)
                    }
                }
            }
            "error" -> {
                val message = item["message"]?.jsonPrimitive?.contentOrNull ?: "语音通话失败"
                if (!closed) onError?.invoke(message)
            }
            else -> Unit
        }
    }

    // ── 播放 ──────────────────────────────────────────────────────────

    /** 服务端阶段帧：speaking 保持回复中电平；listening/barge_in 且在播时等播完再落聆听。 */
    private fun handleServerPhase(phase: String) {
        onServerPhase?.invoke(phase)
        when (phase) {
            "speaking" -> {
                serverSpeaking = true
                val playing = synchronized(playerLock) { player != null } || playbackQueue.isNotEmpty()
                if (!playing) onRemoteLevel?.invoke(SPEAKING_HOLD_LEVEL)
            }
            "listening", "barge_in" -> {
                serverSpeaking = false
                val playing = synchronized(playerLock) { player != null } || playbackQueue.isNotEmpty()
                if (!playing) onRemoteLevel?.invoke(0f)
            }
            else -> Unit
        }
    }

    private fun startPlaybackLoop() {
        playbackThread = Thread({ playbackLoop() }, "local-voice-play").apply {
            isDaemon = true
            start()
        }
    }

    private fun playbackLoop() {
        while (running && !closed) {
            val clip = runCatching { playbackQueue.poll(100, TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
            if (clip.generation != playbackGeneration.get()) continue
            runCatching { playClip(clip) }
                .onFailure { reason ->
                    if (!closed) onError?.invoke("音频播放失败：${reason.message ?: "未知错误"}")
                }
        }
    }

    private fun playClip(clip: AudioClip) {
        val ext = when {
            clip.mime.startsWith("audio/wav") -> "wav"
            clip.mime.startsWith("audio/mpeg") -> "mp3"
            clip.mime.startsWith("audio/ogg") -> "ogg"
            else -> "bin"
        }
        val file = File(appContext.cacheDir, "voice_call_${clip.id}.$ext")
        file.writeBytes(clip.bytes)
        val mp = MediaPlayer()
        try {
            val latch = CountDownLatch(1)
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setOnCompletionListener { latch.countDown() }
            mp.setOnErrorListener { _, _, _ ->
                latch.countDown()
                true
            }
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            val stale = synchronized(playerLock) {
                if (playbackGeneration.get() != clip.generation) {
                    true
                } else {
                    player = mp
                    false
                }
            }
            if (stale) return
            // 录音/播放器状态变化后路由可能被系统重置；每次开播前重新落一次路由
            applyAudioRoute()
            mp.start()
            onRemoteLevel?.invoke(PLAYING_LEVEL)
            while (latch.count > 0 && playbackGeneration.get() == clip.generation) {
                if (latch.await(50, TimeUnit.MILLISECONDS)) break
            }
        } finally {
            synchronized(playerLock) {
                if (player === mp) player = null
            }
            runCatching { mp.stop() }
            runCatching { mp.release() }
            val stillActive = serverSpeaking || playbackQueue.isNotEmpty()
            onRemoteLevel?.invoke(if (stillActive) SPEAKING_HOLD_LEVEL else 0f)
            runCatching { file.delete() }
        }
        if (!closed && playbackGeneration.get() == clip.generation) {
            sendPlaybackDone(clip.id)
        }
    }

    private fun interruptPlayback() {
        serverSpeaking = false
        playbackGeneration.incrementAndGet()
        playbackQueue.clear()
        synchronized(audioLock) {
            currentAudioId = null
            currentBuffer = null
        }
        synchronized(playerLock) {
            runCatching { player?.stop() }
            runCatching { player?.release() }
            player = null
        }
        onRemoteLevel?.invoke(0f)
    }

    private fun sendPlaybackDone(audioId: String) {
        val ws = wsClient ?: return
        val sid = streamId ?: return
        val frame = buildJsonObject {
            put("kind", "playback_done")
            put("id", audioId)
        }
        runCatching { ws.sendData(sid, frame.toString()) }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        /** 100ms 单声道 PCM16 字节数：16000 * 0.1 * 2 */
        const val CHUNK_BYTES = 3200
        /** 实际播放音频时的远端电平。 */
        const val PLAYING_LEVEL = 0.6f
        /** 服务端 speaking 但暂无音频（TTS 合成中/句间）的保持电平（高于 Speaking 判定阈 0.08）。 */
        const val SPEAKING_HOLD_LEVEL = 0.12f
        /** 本地打断能量阈：听筒 / 扬声器。播放期通信模式 AEC/NS 会将近端语音压到
         *  约 0.01~0.02 RMS（2026-12-24 实测），阈值须低于该值才能打断。 */
        const val BARGE_LEVEL_EARPIECE = 0.012f
        const val BARGE_LEVEL_SPEAKER = 0.02f
        /** 本地打断确认时长（ms）。 */
        const val BARGE_CONFIRM_MS = 200
    }
}