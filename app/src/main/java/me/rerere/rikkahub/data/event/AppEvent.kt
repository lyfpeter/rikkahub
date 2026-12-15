package me.rerere.rikkahub.data.event

import me.rerere.ai.ui.UIMessage
import kotlin.uuid.Uuid

sealed class AppEvent {
    data object OpenUsageAccessSettings : AppEvent()

    /** 聊天生成过程中的流式更新，由 ChatNotificationManager 消费用于 Live Update 通知。 */
    data class ChatGenerationUpdate(
        val conversationId: Uuid,
        val lastMessage: UIMessage,
        val senderName: String,
    ) : AppEvent()

    /**
     * 聊天生成结束（完成、失败或取消）。
     * [contentPreview] 为 null 时仅取消 Live Update 通知，不发送完成通知。
     */
    data class ChatGenerationEnded(
        val conversationId: Uuid,
        val senderName: String,
        val contentPreview: String?,
    ) : AppEvent()

    /** lyfclaw 后端定时任务推送到达，由后台 SSE 订阅发出，ChatNotificationManager 消费为本地通知。 */
    data class LyfclawPushReceived(
        val conversationId: Uuid,
        val senderName: String,
        val contentPreview: String,
    ) : AppEvent()

    /**
     * TTS 播报即将开始（2026-12-15）：ChatService 的播报链路发出，聊天页
     * 消费以暂停语音气泡回放——两套播放器互斥避免混音（气泡回放是用户
     * 主动行为，播报让路；播报打断逻辑见 VoiceAnnouncementManager）。
     */
    data object VoiceAnnouncementStarting : AppEvent()
}
