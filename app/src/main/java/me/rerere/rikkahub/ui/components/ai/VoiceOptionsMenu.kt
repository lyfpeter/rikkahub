package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AudioWaveform
import me.rerere.hugeicons.stroke.Call02
import me.rerere.hugeicons.stroke.Voice
import me.rerere.rikkahub.R

/**
 * 麦克风长按的语音选项菜单（对齐 openclaw）：听写 / 语音消息 / 实时通话。
 * 不可用项置灰；Talk 额外给「需登录且服务端已配置」提示。
 */
@Composable
fun VoiceOptionsMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    dictationEnabled: Boolean,
    voiceNoteEnabled: Boolean,
    talkEnabled: Boolean,
    onDictation: () -> Unit,
    onVoiceNote: () -> Unit,
    onTalk: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        VoiceOptionItem(
            icon = HugeIcons.Voice,
            label = stringResource(R.string.composer_voice_dictation),
            enabled = dictationEnabled,
            onClick = {
                onDismissRequest()
                onDictation()
            },
        )
        VoiceOptionItem(
            icon = HugeIcons.AudioWaveform,
            label = stringResource(R.string.composer_voice_note),
            enabled = voiceNoteEnabled,
            onClick = {
                onDismissRequest()
                onVoiceNote()
            },
        )
        VoiceOptionItem(
            icon = HugeIcons.Call02,
            label = stringResource(R.string.composer_voice_talk),
            enabled = talkEnabled,
            hint = if (talkEnabled) null else stringResource(R.string.composer_voice_talk_unavailable),
            onClick = {
                onDismissRequest()
                onTalk()
            },
        )
    }
}

@Composable
private fun VoiceOptionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    hint: String? = null,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        enabled = enabled,
        onClick = onClick,
        leadingIcon = {
            Icon(imageVector = icon, contentDescription = null)
        },
        text = {
            Column {
                Text(label)
                if (hint != null) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}
