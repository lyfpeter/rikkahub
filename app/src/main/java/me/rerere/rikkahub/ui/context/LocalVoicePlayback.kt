package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.staticCompositionLocalOf
import me.rerere.rikkahub.data.voice.VoicePlaybackController

/**
 * 语音气泡回放控制器（应用级唯一实例，见 [VoicePlaybackController]：同一时刻只播一条语音）。
 *
 * 由聊天页在根部提供；语音气泡（[me.rerere.rikkahub.ui.components.message.ChatMessageVoiceBubble]）
 * 从这里取控制器做播放/暂停。未提供时为 null，气泡退化为不可播放的静态展示（如导出预览）。
 */
val LocalVoicePlayback = staticCompositionLocalOf<VoicePlaybackController?> { null }
