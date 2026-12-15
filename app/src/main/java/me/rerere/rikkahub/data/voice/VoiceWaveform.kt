package me.rerere.rikkahub.data.voice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * Live 语音通话的可视化电平与波形（P4 打磨，2026-12-15）。
 *
 * 电平口径（与采集侧 [VoiceAudioRecorder] 的 RMS 计算同源）：
 * dBFS = 20·log10(rms)，取 -50dB..0dB 窗口映射 0f..1f；电平计平滑
 * new = old·0.8 + raw·0.2（跨端通用平滑参数），避免波形抖动。
 */
object VoiceLevelMeter {
    /** RMS → 0..1（dBFS 过 50dB 窗口）。 */
    fun normalized(rms: Double): Float =
        ((20.0 * log10(max(rms, 1e-7)) + 50.0) / 50.0).coerceIn(0.0, 1.0).toFloat()

    /** 波形计平滑（新电平 = 上次·0.8 + 原始·0.2）。 */
    fun smoothed(previous: Float, raw: Float): Float = previous * 0.8f + raw * 0.2f
}

/** 可复用的平滑电平计（0..1；[update] 喂 RMS）。 */
class SmoothLevelMeter {
    var level by mutableFloatStateOf(0f)
        private set

    /** 喂一帧原始 RMS，返回平滑后的 0..1 电平。 */
    fun update(rms: Float): Float {
        level = VoiceLevelMeter.smoothed(level, VoiceLevelMeter.normalized(rms.toDouble()))
        return level
    }

    fun reset() {
        level = 0f
    }
}

/**
 * 会话波形的四相模型（借鉴业界 Talk 波形的设计经验并按本仓四态改造）：
 *
 * - [Idle]：未在通话——平线、低透明度；
 * - [Thinking]：连接中 / 等待模型——**没有真实音频，合成呼吸波**（界面不冻结）；
 * - [Listening]：己方说话中——[level] 为实时麦克风电平；
 * - [Speaking]：对方（Live 模型 / 委托播报）发声——[level] 为播放包络。
 */
sealed interface VoiceWavePhase {
    data object Idle : VoiceWavePhase
    data object Thinking : VoiceWavePhase
    data class Listening(val level: Float) : VoiceWavePhase
    data class Speaking(val level: Float) : VoiceWavePhase
}

/** 四相波形动画的纯数学（无 Compose 依赖，可 JVM 单测）。 */
object VoiceWaveMath {

    /** 合成呼吸 / 脉冲的包络系数（Idle 平线为零高度基线）。 */
    fun syntheticPulse(phaseSeconds: Float, barIndex: Int, barCount: Int): Float {
        val center = (barCount - 1) / 2f
        // 空间包络：中间柱最高，向两侧衰减（视觉重心在中间）。
        val spatial = 1f - abs(barIndex - center) / (center + 1f) * 0.28f
        // 时间脉冲：错相正弦，加基线让静止感消失但幅度克制。
        val pulse = 0.7f + 0.3f * ((sin(phaseSeconds + barIndex * 0.9f) + 1f) / 2f)
        return spatial * pulse
    }

    /** 一根柱的归一化高度（0..1）：真实电平存在则按电平放大合成包络。 */
    fun barHeight(
        phase: VoiceWavePhase,
        phaseSeconds: Float,
        barIndex: Int,
        barCount: Int,
    ): Float = when (phase) {
        is VoiceWavePhase.Idle -> 0f
        is VoiceWavePhase.Thinking -> syntheticPulse(phaseSeconds, barIndex, barCount) * 0.5f
        is VoiceWavePhase.Listening -> syntheticPulse(phaseSeconds, barIndex, barCount) * (0.25f + phase.level)
        is VoiceWavePhase.Speaking -> syntheticPulse(phaseSeconds, barIndex, barCount) * (0.25f + phase.level)
    }

    /** Thinking 呼吸的角频率（rad/s）——约 0.87Hz，缓慢不催促。 */
    const val THINKING_OMEGA = 5.5f

    fun thinkingPhaseSeconds(elapsedMs: Long): Float = (elapsedMs / 1000f) * THINKING_OMEGA

    /** 通用相位推进（Listening/Speaking 与 Thinking 同基频即可视觉统一）。 */
    fun phaseSeconds(elapsedMs: Long): Float = (elapsedMs / 1000f) * THINKING_OMEGA
}
