package me.rerere.rikkahub.ui.components.message

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.core.net.toUri
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Pause
import me.rerere.hugeicons.stroke.Play
import me.rerere.rikkahub.R

/**
 * 按压进度：按下趋向 1，松开回到 0，用来让容器的圆角在按下时收紧。
 * 回弹时可能略微超出 0..1
 */
@Composable
internal fun animatePressProgress(interactionSource: InteractionSource): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "PressProgress",
    )
}

internal fun Context.openLocalFile(url: String) {
    val intent = Intent(Intent.ACTION_VIEW)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.data = if (
        url.startsWith("http://") || url.startsWith("https://") || url.startsWith("data:")
    ) {
        // 远程附件（direct 出站媒体：签名下载链接 / data URL）：系统浏览器/播放器
        // 直接打开。FileProvider 只接受本地路径，远程 URL 走 toFile() 会抛异常。
        url.toUri()
    } else {
        FileProvider.getUriForFile(this, "$packageName.fileprovider", url.toUri().toFile())
    }
    startActivity(Intent.createChooser(intent, null))
}

// 视频、音频附件：和图片缩略图等高的色块
@Composable
internal fun ChatMessageMediaTile(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(lerp(20.dp, 8.dp, pressProgress)),
        color = MaterialTheme.colorScheme.secondaryContainer,
        interactionSource = interactionSource,
    ) {
        Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * 语音消息气泡（设计稿 `docs/plans/voice-chained-mode-2026-11-30.md` §4.1.1）：
 * **波形 + 时长**，点一下用本地音频回放。
 *
 * 音频只留在本机（α-0 不上云），播放交给 [VoicePlaybackController]；气泡本身不碰转写，
 * 转写文本是紧随其后的 [me.rerere.ai.ui.UIMessagePart.Text] 正文。
 *
 * @param url 本地音频地址（`file://...`）
 * @param durationMs 录音时长（毫秒），来自 [me.rerere.ai.ui.VoiceMessageMetadata]
 * @param amplitudes 整段波形包络（0f..1f），来自 metadata；空则退化为等宽占位
 * @param isActive 当前这条音频是不是「正在播放/暂停中的那条」
 * @param isPlaying [isActive] 为真时是否播放中
 * @param progress 播放进度 0f..1f（[isActive] 为真时有效），用于给波形打高亮
 * @param onClick 点击气泡：播放 / 暂停 / 切换
 */
@Composable
internal fun ChatMessageVoiceBubble(
    url: String,
    durationMs: Long,
    amplitudes: List<Float>,
    isActive: Boolean,
    isPlaying: Boolean,
    progress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val containerColor = MaterialTheme.colorScheme.secondaryContainer
    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(lerp(20.dp, 14.dp, pressProgress)),
        color = containerColor,
        interactionSource = interactionSource,
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 140.dp, max = 260.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(contentColor.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isActive && isPlaying) HugeIcons.Pause else HugeIcons.Play,
                    contentDescription = stringResource(R.string.voice_message_play),
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
            }

            VoiceBubbleWaveform(
                amplitudes = amplitudes,
                progress = if (isActive) progress else 0f,
                active = isActive,
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp),
            )

            Text(
                text = formatVoiceDuration(durationMs),
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** 气泡内的波形：左半（已播部分）用高亮色，右半用弱色。 */
@Composable
private fun VoiceBubbleWaveform(
    amplitudes: List<Float>,
    progress: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val playedColor = MaterialTheme.colorScheme.primary
    val restColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.35f)
    Canvas(modifier = modifier) {
        val bars = amplitudes.ifEmpty { List(24) { 0.35f } }
        val count = bars.size
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val minHeight = 2.dp.toPx()
        val playedX = size.width * progress.coerceIn(0f, 1f)
        bars.forEachIndexed { index, amplitude ->
            val barHeight = (amplitude.coerceIn(0f, 1f) * size.height).coerceAtLeast(minHeight)
            val left = index * (barWidth + gap)
            val top = (size.height - barHeight) / 2f
            val played = active && (left + barWidth / 2f) <= playedX
            drawRoundRect(
                color = if (played) playedColor else restColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

private fun formatVoiceDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
}

// 文件胶囊：文档附件、工作区里改过的文件
@Composable
internal fun ChatMessageFileChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.tertiaryContainer,
    icon: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(percent = lerp(50, 22, pressProgress).coerceIn(0, 50)),
        color = color,
        interactionSource = interactionSource,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon?.invoke()
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp),
            )
        }
    }
}
