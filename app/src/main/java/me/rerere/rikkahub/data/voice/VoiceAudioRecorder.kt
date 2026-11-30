package me.rerere.rikkahub.data.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 一次录音的产出：WAV 文件 + 时长 + 整段波形。
 *
 * 波形在气泡里回放时用（设计稿 §4.1.1「语音消息气泡 = 波形 + 时长」）；
 * 由于 [VoiceAudioRecorder.amplitudes] 只是实时滚动窗口（仅最近若干帧），这里单独保存
 * 抽稀后的整段包络，避免气泡只画得出最后一小截。
 *
 * @property file 落盘的 WAV 文件
 * @property durationMs 录音时长（毫秒）
 * @property amplitudes 整段波形包络（归一化 0f..1f，固定长度以内）
 */
data class VoiceRecording(
    val file: File,
    val durationMs: Long,
    val amplitudes: List<Float>,
)

/**
 * 本地录音器：用 [AudioRecord] 采 PCM16 → 落成 WAV 文件。
 *
 * 与旧 `speech` 模块的流式 ASR 控制器不同，本类**不做任何识别/转写**——只负责采集音频，
 * 产出可供后端 STT（`POST /api/tenant/voice/stt`）使用的 WAV 文件。
 * 「客户端不转写、只录音上传」是本次瘦客户端改造的一部分。
 *
 * 采集使用 `VOICE_COMMUNICATION` 音源、16kHz 单声道 16bit，与后端 STT 的上游（Whisper 等）
 * 期望格式一致，无需重采样。
 */
@Stable
class VoiceAudioRecorder(
    private val outputDir: File,
    private val scope: CoroutineScope,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) {
    /** 实时波形（RMS 归一化到 0f..1f，最多 [MAX_AMPLITUDES] 个采样点）。 */
    var amplitudes by mutableStateOf<List<Float>>(emptyList())
        private set

    /** 已录制时长（毫秒），随采集实时更新。 */
    var elapsedMs by mutableStateOf(0L)
        private set

    private var audioRecord: AudioRecord? = null
    private var captureJob: Job? = null
    private val pcm = ByteArrayOutputStream()

    /** 整段波形包络：逐帧 RMS 原样累积，[stop] 时抽稀成固定长度给气泡回放。 */
    private val envelope = ArrayList<Float>()
    private var startedAt = 0L

    val isRecording: Boolean get() = captureJob != null

    /** 请求音频焦点并开始采集；重复调用无副作用。 */
    @SuppressLint("MissingPermission")
    fun start() {
        if (captureJob != null) return
        amplitudes = emptyList()
        envelope.clear()
        elapsedMs = 0L
        pcm.reset()

        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = minBuffer
            .coerceAtLeast(sampleRate / 10 * 2)
            .coerceAtLeast(4096)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize * 2,
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }
        audioRecord = recorder
        recorder.startRecording()
        startedAt = SystemClock.elapsedRealtime()
        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(bufferSize)
            try {
                while (isActive) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        pcm.write(buffer, 0, read)
                        val amplitude = rmsAmplitude(buffer, read)
                        amplitudes = amplitudes.appendAmplitude(amplitude)
                        // 整段包络逐帧累积（封顶后按帧抽稀，避免长录音内存膨胀）
                        envelope.addAmplitude(amplitude)
                        elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    } else if (read < 0) {
                        // 采集出错（设备被抢占等）：退出循环，交由 stop() 收尾。
                        break
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                audioRecord = null
            }
        }
    }

    /**
     * 结束采集并写出 WAV 文件。
     *
     * 先 cancel 并 join 采集协程，确保最后一批 PCM 已写入，再做封装——避免「读线程仍在写、
     * 主线程已快照」的竞态截断。
     *
     * @return 录音产出（文件 + 时长 + 整段波形）；无有效音频（时长过短 / 设备无声）时返回 `null`。
     */
    suspend fun stop(): VoiceRecording? {
        captureJob?.cancelAndJoin()
        captureJob = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        val data = pcm.toByteArray()
        if (data.isEmpty()) return null

        val out = File(outputDir, "voice_${System.currentTimeMillis()}.wav")
        runCatching {
            FileOutputStream(out).use { it.write(pcm16ToWav(data, sampleRate, 1, 16)) }
        }.onFailure { return null }
        if (out.length() <= WAV_HEADER_BYTES) return null

        // 用实际 PCM 字节数换算时长，比计时器更贴近音频真实长度
        val bytesPerSample = 2L // PCM16 单声道
        val durationMs = data.size * 1000L / (sampleRate * bytesPerSample)
        return VoiceRecording(
            file = out,
            durationMs = durationMs,
            amplitudes = envelope.downsampleTo(ENVELOPE_BARS),
        )
    }

    /** 丢弃本次录音，释放麦克风（无 WAV 产出）。 */
    suspend fun cancel() {
        captureJob?.cancelAndJoin()
        captureJob = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        pcm.reset()
        envelope.clear()
        amplitudes = emptyList()
        elapsedMs = 0L
    }

    /** 非挂起的兜底释放（组件销毁时调用；不保证最后一批数据落盘）。 */
    fun release() {
        captureJob?.cancel()
        captureJob = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        pcm.reset()
        envelope.clear()
    }

    companion object {
        /** 16kHz：与后端 STT 上游（Whisper 等）一致，免重采样。 */
        const val DEFAULT_SAMPLE_RATE = 16_000

        private const val MAX_AMPLITUDES = 32
        private const val WAV_HEADER_BYTES = 44L

        /** 气泡波形柱数：与 [MAX_AMPLITUDES] 同量级，够表达包络又不至于密。 */
        const val ENVELOPE_BARS = 32

        /** 整段包络在录制中的封顶长度（超过后按 2 帧并 1 抽稀，保持实时可视化）。 */
        private const val ENVELOPE_RAW_CAP = 4096

        /** 累积一帧振幅；超出 [ENVELOPE_RAW_CAP] 时抽稀一半，控制内存与长度。 */
        private fun MutableList<Float>.addAmplitude(amplitude: Float) {
            add(amplitude)
            if (size > ENVELOPE_RAW_CAP) {
                val halved = ArrayList<Float>(size / 2)
                var i = 0
                while (i + 1 < size) {
                    halved.add((this[i] + this[i + 1]) / 2f)
                    i += 2
                }
                clear()
                addAll(halved)
            }
        }

        /**
         * 把任意长度的包络重采样成固定 [bars] 根柱，取每桶峰值（比均值更保留语音起伏）。
         */
        fun List<Float>.downsampleTo(bars: Int): List<Float> {
            if (isEmpty() || bars <= 0) return emptyList()
            if (size <= bars) return this
            return List(bars) { index ->
                val start = (index.toLong() * size / bars).toInt()
                val end = (((index + 1).toLong() * size / bars).toInt()).coerceAtLeast(start + 1)
                    .coerceAtMost(size)
                var peak = 0f
                for (i in start until end) {
                    if (this[i] > peak) peak = this[i]
                }
                peak
            }
        }

        /** 按采样 RMS 计算一帧的归一化振幅（-60dB ~ 0dB → 0f ~ 1f）。 */
        private fun rmsAmplitude(buffer: ByteArray, readBytes: Int): Float {
            val shorts = ByteBuffer.wrap(buffer, 0, readBytes)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
            var sum = 0.0
            val count = shorts.remaining()
            if (count == 0) return 0f
            for (i in 0 until count) {
                val sample = shorts[i].toDouble()
                sum += sample * sample
            }
            val linear = (sqrt(sum / count) / Short.MAX_VALUE).toFloat()
            if (linear < 1e-6f) return 0f
            val db = 20f * log10(linear)
            return ((db + 60f) / 60f).coerceIn(0f, 1f)
        }

        private fun List<Float>.appendAmplitude(amplitude: Float): List<Float> {
            val list = if (size >= MAX_AMPLITUDES) drop(1) else this
            return list + amplitude
        }

        /** 把 raw PCM16 little-endian 数据封装成最小 WAV (RIFF/WAVE/fmt/data)。 */
        private fun pcm16ToWav(
            pcm: ByteArray,
            sampleRate: Int,
            channels: Int,
            bitsPerSample: Int,
        ): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            val dataSize = pcm.size
            val out = ByteArrayOutputStream(44 + dataSize)
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLE(out, 36 + dataSize)
            out.write("WAVE".toByteArray(Charsets.US_ASCII))
            out.write("fmt ".toByteArray(Charsets.US_ASCII))
            writeIntLE(out, 16)
            writeShortLE(out, 1) // PCM
            writeShortLE(out, channels)
            writeIntLE(out, sampleRate)
            writeIntLE(out, byteRate)
            writeShortLE(out, blockAlign)
            writeShortLE(out, bitsPerSample)
            out.write("data".toByteArray(Charsets.US_ASCII))
            writeIntLE(out, dataSize)
            out.write(pcm)
            return out.toByteArray()
        }

        private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
            out.write((value shr 16) and 0xFF)
            out.write((value shr 24) and 0xFF)
        }

        private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
        }
    }
}
