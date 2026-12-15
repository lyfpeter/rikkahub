package me.rerere.rikkahub.data.voice

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Voice
import me.rerere.hugeicons.stroke.Zap

/**
 * Live 全双工通话状态条（voice-live P2）：替换输入行显示于输入框内。
 *
 * - [LiveVoiceSessionController.Phase.Connecting]：呼吸闪点 + 「连接中」；
 * - [LiveVoiceSessionController.Phase.Active]：闪点常亮 + 静音切换 + 通话时长；
 * - [LiveVoiceSessionController.Phase.Error]：错误文案 + 点「关闭」复位。
 */
@Composable
fun LiveVoiceStatusRow(
    phase: LiveVoiceSessionController.Phase,
    micMuted: Boolean,
    errorMessage: String?,
    onToggleMute: () -> Unit,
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

    val transition = rememberInfiniteTransition(label = "live-pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "live-pulse-alpha",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (phase == LiveVoiceSessionController.Phase.Active) HugeIcons.Zap else HugeIcons.Voice,
            contentDescription = null,
            tint = if (phase == LiveVoiceSessionController.Phase.Active) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.tertiary
            },
            modifier = Modifier
                .size(18.dp)
                .alpha(if (phase == LiveVoiceSessionController.Phase.Active) 1f else pulse),
        )
        Text(
            text = when {
                phase == LiveVoiceSessionController.Phase.Connecting -> "连接中…"
                phase == LiveVoiceSessionController.Phase.Error -> (errorMessage ?: "通话已断开")
                micMuted -> "通话中（已静音）%d:%02d".format(elapsedSec / 60, elapsedSec % 60)
                else -> "通话中 %d:%02d".format(elapsedSec / 60, elapsedSec % 60)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (phase == LiveVoiceSessionController.Phase.Error) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (phase == LiveVoiceSessionController.Phase.Active) {
            Text(
                text = if (micMuted) "取消静音" else "静音",
                style = MaterialTheme.typography.labelLarge,
                color = if (micMuted) Color.Unspecified else MaterialTheme.colorScheme.primary,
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
