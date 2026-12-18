package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 全量历史回拉的**跨会话去重 + 稳定排序**（2026-12-18 重装后历史混乱修复）。
 *
 * 背景：[ChatService.syncLyfclawBotHistory] 把同一 bot 在服务端的所有直聊会话
 * 拍平进一个窗口，原先只 `sortedBy { epoch }`：
 * - 同一轮消息在多个会话里都有副本（fork / 归属重建 / 会话迁移）时原样重复；
 * - 同秒消息的顺序取决于 listSessions 顺序与并发拉取完成先后，每次回拉都可能重排。
 *
 * 这里只删**跨会话**的重复：同一用户在**同一会话**里连发两遍相同内容是真实行为，
 * 不去重。排序键为 `(epoch, sessionId, 会话内原序号)`，同秒也有确定顺序。
 */
internal data class SessionMessage(
    val sessionId: String,
    val index: Int,
    val epoch: Double,
    val message: UIMessage,
)

internal object LyfclawHistoryDedup {

    fun dedupAndSort(
        items: List<SessionMessage>,
        textOf: (UIMessage) -> String,
        mediaSigOf: (List<UIMessagePart>) -> String,
    ): List<SessionMessage> {
        val sorted = items.sortedWith(
            compareBy({ it.epoch }, { it.sessionId }, { it.index }),
        )
        val firstSeenSession = HashMap<String, String>()
        return sorted.filter { item ->
            val sig = signature(item.message, textOf, mediaSigOf) ?: return@filter true
            val seen = firstSeenSession[sig]
            when {
                seen == null -> {
                    firstSeenSession[sig] = item.sessionId
                    true
                }
                // 同会话内的重复是真实发言，保留
                seen == item.sessionId -> true
                else -> false
            }
        }
    }

    /** 无法给出可靠签名（空文本、无工具 id、无媒体）时返回 null：不去重，宁可多留。 */
    private fun signature(
        msg: UIMessage,
        textOf: (UIMessage) -> String,
        mediaSigOf: (List<UIMessagePart>) -> String,
    ): String? {
        val text = LyfclawMergeText.normalize(textOf(msg))
        val toolIds = msg.parts.filterIsInstance<UIMessagePart.Tool>()
            .joinToString(",") { it.toolCallId }
        val mediaSig = mediaSigOf(msg.parts)
        return when {
            text.isNotEmpty() -> "${msg.role}|$text|$toolIds|$mediaSig"
            mediaSig.isNotEmpty() -> "${msg.role}|$mediaSig|$toolIds"
            toolIds.isNotEmpty() -> "${msg.role}|$toolIds"
            else -> null
        }
    }
}
