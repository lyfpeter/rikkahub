package me.rerere.rikkahub.data.voice

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sin
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01

/**
 * Live 全双工通话状态条（voice-live P4 打磨，2026-12-15 借鉴 Talk 波形设计）：
 *
 * - 连接中 / 等待：**合成呼吸波**（四相模型的 Thinking——没有真实音频也不静止）；
 * - 通话中：按 [wavePhase] 分 Listening（「聆听中」+ 低幅波形）/ Speaking
 *   （「回复中」+ 远端播放电平驱动波形），随电平实时切换；
 * - Error：错误文案 + 关闭复位。
 */
@Composable
fun LiveVoiceStatusRow(
    phase: LiveVoiceSessionController.Phase,
    wavePhase: VoiceWavePhase,
    micMuted: Boolean,
    speakerOn: Boolean,
    errorMessage: String?,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onDismiss: () -> Unit,
) {
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(phase) {
        elapsedSec = 0
        while (phase == LiveVoiceSessionController.Phase.Active) {
            kotlinx.coroutines.delay(1_000)
            elapsedSec++
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiveWaveGlyph(wavePhase)
        Text(
            text = statusText(phase, wavePhase, micMuted, errorMessage, elapsedSec),
            style = MaterialTheme.typography.bodyMedium,
            color = if (phase == LiveVoiceSessionController.Phase.Error) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (phase == LiveVoiceSessionController.Phase.Active) {
            Text(
                // 展示当前输出路由（点按切换）；切换后文案随之变化，避免误以为仍是听筒
                text = if (speakerOn) "扬声器" else "听筒",
                style = MaterialTheme.typography.labelLarge,
                color = if (speakerOn) {
                    MaterialTheme.colorScheme.primary
                } else {
                    androidx.compose.ui.graphics.Color.Unspecified
                },
                modifier = Modifier.clickable { onToggleSpeaker() },
            )
            Text(
                text = if (micMuted) "取消静音" else "静音",
                style = MaterialTheme.typography.labelLarge,
                color = if (micMuted) {
                    androidx.compose.ui.graphics.Color.Unspecified
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .clickable { onToggleMute() },
            )
        }
        Icon(
            imageVector = HugeIcons.Cancel01,
            contentDescription = "挂断",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .size(22.dp)
                .clickable { onDismiss() },
        )
    }
}

/** 状态文案（窄状态通道：phase + wavePhase + muted 三个信号派生）。 */
private fun statusText(
    phase: LiveVoiceSessionController.Phase,
    wavePhase: VoiceWavePhase,
    micMuted: Boolean,
    errorMessage: String?,
    elapsedSec: Int,
): String = when {
    phase == LiveVoiceSessionController.Phase.Connecting -> "连接中…"
    phase == LiveVoiceSessionController.Phase.Error -> (errorMessage ?: "通话已断开")
    micMuted -> "通话中（已静音）%d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    wavePhase is VoiceWavePhase.Thinking -> "思考中 %d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    wavePhase is VoiceWavePhase.Speaking -> "回复中 %d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    else -> "聆听中 %d:%02d".format(elapsedSec / 60, elapsedSec % 60)
}

/**
 * 四相波形 glyph：5 条错相圆头竖线。
 *
 * - Idle：低透明度平线（占位，一般只在 Error 时短暂可见）；
 * - Thinking：合成呼吸（无真实音频）；
 * - Listening / Speaking：合成包络 × (0.25 + level)——真实电平放大波幅。
 *
 * 动画驱动用无限过渡的 0..2π 相位（720ms 一圈 ≈ 0.87Hz，跨相视觉统一）。
 */
@Composable
private fun LiveWaveGlyph(phase: VoiceWavePhase) {
    val active = phase !is VoiceWavePhase.Idle
    val color = if (phase is VoiceWavePhase.Speaking) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.tertiary
    }
    var animationMs by remember { mutableLongStateOf(0L) }
    if (active) {
        val t = rememberInfiniteTransition(label = "live-wave")
        val angle by t.animateFloat(
            initialValue = 0f,
            targetValue = (Math.PI * 2).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 720, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "live-wave-angle",
        )
        animationMs = (angle / (Math.PI * 2).toFloat() * 720f).toLong()
    }

    Canvas(modifier = Modifier.size(width = 22.dp, height = 18.dp)) {
        val stroke = 1.6.dp.toPx()
        val barCount = 5
        val phaseSeconds = animationMs / 1000f * VoiceWaveMath.THINKING_OMEGA
        val idleAlpha = if (phase is VoiceWavePhase.Idle) 0.3f else 1f
        repeat(barCount) { index ->
            val h = VoiceWaveMath.barHeight(phase, phaseSeconds, index, barCount)
            // 平线基线：高度为零时仍画一个点高度，保持 5 柱轮廓可辨。
            val half = ((size.height - stroke * 2f) * h.coerceAtLeast(0.08f)) / 2f
            val x = size.width * (index + 0.5f) / barCount
            drawLine(
                color = color.copy(alpha = idleAlpha),
                start = Offset(x, center.y - half),
                end = Offset(x, center.y + half),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
