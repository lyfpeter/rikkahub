package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.Voice
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.voice.VoiceAudioRecorder
import me.rerere.rikkahub.data.voice.VoiceRecording
import java.io.File

/**
 * 语音消息录制条的阶段：空闲（待开始）/ 录音中 / 转写中（录音已停、等后端返回） / 已转写（待发送）。
 *
 * 与旧实现的差异：**客户端不再做本地转写**——`Transcribing` 阶段把音频上传后端、由服务端 STT
 * 返回文本，因此「转写中」是一个真实的异步等待态（旧实现里转写是随 ASR 流实时回流的）。
 */
enum class VoiceRecorderPhase { Idle, Recording, Transcribing, Recorded }

/** 单次录音上限，超过自动停止（与设计稿 §4.1.1 一致）。 */
const val VOICE_RECORDING_MAX_MS: Long = 120_000L

/**
 * 录音条「发送」时交给调用方的载荷：音频产出 + 后端转写文本。
 *
 * 调用方（聊天页）负责把音频持久化（复制进托管目录）并随消息一起落库，
 * 这样气泡才有可回放的本地文件——录音器自身只写临时目录。
 */
data class VoiceMessageSendRequest(
    val recording: VoiceRecording,
    val transcript: String,
)

/** 「转写中」阶段态：驱动录音条展示上传/识别进度。 */
data class VoiceTranscriptionUiState(
    val phase: VoiceRecorderPhase = VoiceRecorderPhase.Idle,
    val elapsedMs: Long = 0L,
    val amplitudes: List<Float> = emptyList(),
    val transcript: String = "",
)

/**
 * 语音消息录制条（设计稿 `docs/plans/voice-chained-mode-2026-11-30.md` §4.1.1）。
 *
 * 三段式「录 → 停 → 发」：录音中替换输入框位置，自左向右为「删除 / 时长 / 波形 + 转写预览 / 停止 / 发送」。
 *
 * 纯展示组件——状态由 [VoiceMessageRecorderState] 持有，波形来自 [VoiceAudioRecorder] 的实时 RMS；
 * **转写由后端完成**（录音 → 上传 → `/voice/stt`），本组件不接触任何本地转写。
 */
@Composable
fun VoiceMessageRecorder(
    phase: VoiceRecorderPhase,
    elapsedMs: Long,
    amplitudes: List<Float>,
    transcript: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onDelete: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
    ) {
        if (phase == VoiceRecorderPhase.Idle) {
            IdleStartBar(contentColor = contentColor, onStart = onStart)
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = HugeIcons.Delete01,
                        contentDescription = stringResource(R.string.voice_message_delete),
                        tint = contentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Text(
                    text = formatDuration(elapsedMs),
                    color = contentColor,
                    style = MaterialTheme.typography.labelLarge,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Waveform(
                        amplitudes = amplitudes,
                        isRecording = phase == VoiceRecorderPhase.Recording,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                    )
                    Text(
                        text = transcript.ifBlank {
                            when (phase) {
                                VoiceRecorderPhase.Recording -> stringResource(R.string.voice_message_listening)
                                VoiceRecorderPhase.Transcribing -> stringResource(R.string.voice_message_transcribing)
                                else -> stringResource(R.string.voice_message_empty)
                            }
                        },
                        color = contentColor,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        maxLines = 1,
                    )
                }

                when (phase) {
                    VoiceRecorderPhase.Recording -> {
                        IconButton(onClick = onStop, modifier = Modifier.size(40.dp)) {
                            Icon(
                                imageVector = HugeIcons.StopCircle,
                                contentDescription = stringResource(R.string.voice_message_stop),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    VoiceRecorderPhase.Transcribing -> {
                        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = contentColor,
                            )
                        }
                    }

                    else -> Unit
                }

                SendTapeButton(
                    enabled = phase == VoiceRecorderPhase.Recorded && transcript.isNotBlank(),
                    onClick = onSend,
                )
            }
        }
    }
}

@Composable
private fun IdleStartBar(
    contentColor: Color,
    onStart: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(onClick = onStart)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Voice,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = stringResource(R.string.voice_message_tap_to_record),
            color = contentColor,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp),
        )
    }
}

@Composable
private fun SendTapeButton(enabled: Boolean, onClick: () -> Unit) {
    val containerColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(containerColor)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = HugeIcons.ArrowUp02,
            contentDescription = stringResource(R.string.voice_message_send),
            tint = contentColor,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 按采样 RMS 实时绘制的波形；[amplitudes] 为空时退化为静默占位。 */
@Composable
private fun Waveform(
    amplitudes: List<Float>,
    isRecording: Boolean,
    modifier: Modifier = Modifier,
) {
    val barColor = if (isRecording) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    }
    Canvas(modifier = modifier) {
        val bars = amplitudes.ifEmpty { List(24) { 0.12f } }
        val count = bars.size
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val minHeight = 2.dp.toPx()
        bars.forEachIndexed { index, amplitude ->
            val barHeight = (amplitude.coerceIn(0f, 1f) * size.height).coerceAtLeast(minHeight)
            val left = index * (barWidth + gap)
            val top = (size.height - barHeight) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
}

/**
 * 录音条会话状态：驱动 [VoiceAudioRecorder] 采集，并把音频交给后端转写。
 *
 * 说明（设计稿 §4.1.1 + 本次瘦客户端改造）：
 * - **客户端不转写**——停止录音后把 WAV 上传后端（`uploadAudio`）再调 `/voice/stt`（`transcribe`），
 *   转写文本由服务端返回；`Transcribing` 阶段即等待此过程的异步态。
 * - 本地只保留录音文件（供后续气泡回放扩展），出站为「音频 + 转写文本」。
 */
@Stable
class VoiceMessageRecorderState internal constructor(
    private val recorder: VoiceAudioRecorder,
    private val scope: CoroutineScope,
    private val maxDurationMs: Long,
    /** 错误文案（i18n 注入）。 */
    private val errorTexts: VoiceErrorTexts,
    /** 把一段录音交给后端转写（上传 + STT），返回识别文本。 */
    private val transcribe: suspend (File) -> String,
) {
    var phase by mutableStateOf(VoiceRecorderPhase.Idle)
        private set

    var elapsedMs by mutableStateOf(0L)
        private set

    var amplitudes by mutableStateOf<List<Float>>(emptyList())
        private set

    var transcript by mutableStateOf("")
        private set

    /** 最近一次录音的产出（文件 + 时长 + 整段波形）；发送时随消息一起交给调用方。 */
    var recording by mutableStateOf<VoiceRecording?>(null)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var timerJob: Job? = null
    private var transcribeJob: Job? = null
    private var pendingFile: File? = null

    /** 开始录音：驱动 [VoiceAudioRecorder] 采集并启动本地计时（波形/时长经 recorder 状态回流）。 */
    fun start() {
        if (phase == VoiceRecorderPhase.Recording || phase == VoiceRecorderPhase.Transcribing) return
        transcript = ""
        errorMessage = null
        recording = null
        elapsedMs = 0L
        amplitudes = emptyList()
        phase = VoiceRecorderPhase.Recording
        recorder.start()
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && phase == VoiceRecorderPhase.Recording) {
                elapsedMs = recorder.elapsedMs
                amplitudes = recorder.amplitudes
                if (elapsedMs >= maxDurationMs) {
                    stop()
                    break
                }
                delay(100)
            }
        }
    }

    /** 结束录音：写盘 → 上传后端转写 → 进入待发送态。 */
    fun stop() {
        if (phase != VoiceRecorderPhase.Recording) return
        timerJob?.cancel()
        timerJob = null
        phase = VoiceRecorderPhase.Transcribing
        transcribeJob = scope.launch {
            try {
                val result = recorder.stop()
                if (result == null) {
                    phase = VoiceRecorderPhase.Idle
                    errorMessage = errorTexts.noAudio
                    return@launch
                }
                pendingFile = result.file
                recording = result
                elapsedMs = result.durationMs
                amplitudes = result.amplitudes
                val text = transcribe(result.file)
                transcript = text
                phase = VoiceRecorderPhase.Recorded
                if (text.isBlank()) errorMessage = errorTexts.emptyTranscript
            } catch (e: Exception) {
                phase = VoiceRecorderPhase.Recorded
                errorMessage = e.message
            } finally {
                transcribeJob = null
            }
        }
    }

    /** 丢弃本次录音，回到空闲态（含取消进行中的转写）。 */
    fun delete() {
        timerJob?.cancel()
        timerJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        scope.launch { recorder.cancel() }
        cleanupFile()
        elapsedMs = 0L
        amplitudes = emptyList()
        transcript = ""
        recording = null
        errorMessage = null
        phase = VoiceRecorderPhase.Idle
    }

    /**
     * 发送后复位 UI 状态。
     *
     * 调用方（聊天页）会把 [recording] 复制进托管目录供气泡回放，因此这里直接删掉 cache 里的
     * 临时录音，避免残留。
     */
    fun reset() {
        timerJob?.cancel()
        timerJob = null
        cleanupFile()
        elapsedMs = 0L
        amplitudes = emptyList()
        transcript = ""
        recording = null
        errorMessage = null
        phase = VoiceRecorderPhase.Idle
    }

    private fun cleanupFile() {
        pendingFile?.takeIf { it.exists() }?.delete()
        pendingFile = null
    }

    /** 组件销毁时释放麦克风与计时器；未发送的临时录音一并清掉。 */
    fun dispose() {
        timerJob?.cancel()
        timerJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        cleanupFile()
        recorder.release()
    }
}

@Composable
fun rememberVoiceMessageRecorderState(
    transcribe: suspend (File) -> String,
    maxDurationMs: Long = VOICE_RECORDING_MAX_MS,
): VoiceMessageRecorderState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dir = remember { File(context.cacheDir, "voice").apply { mkdirs() } }
    // 错误文案（i18n；状态类运行在非 Composable 协程，注入已解析字符串）
    val errorTexts = VoiceErrorTexts(
        noAudio = stringResource(R.string.lyfclaw_voice_no_audio),
        emptyTranscript = stringResource(R.string.chat_page_voice_empty),
    )
    // 转写闭包会随重建（settings/token）变化，用 rememberUpdatedState 让状态机始终调用最新实现，
    // 又不必因闭包身份变化而重建整个录音器。
    val latestTranscribe = rememberUpdatedState(transcribe)
    return remember(scope, maxDurationMs, errorTexts) {
        val recorder = VoiceAudioRecorder(outputDir = dir, scope = scope)
        VoiceMessageRecorderState(
            recorder, scope, maxDurationMs, errorTexts,
        ) { file -> latestTranscribe.value(file) }
    }
}

/** 录音条错误文案（i18n 注入，2026-12-07 遗留 #9：此前硬编码中文）。 */
class VoiceErrorTexts(
    val noAudio: String,
    val emptyTranscript: String,
)
