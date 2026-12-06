package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 发件箱（persistent outbox，openclaw 对齐 2026-12-06）：
 * 发送中掉线/被杀进程不再丢轮 —— enqueue 时落库，派发成功删除；
 * 失败停为 FAILED 供手动重试，永不自动重放（避免「结果未知」时的重复轮次）。
 */
@Entity(
    tableName = "outbox_message",
    indices = [Index("conversation_id")],
)
data class OutboxMessageEntity(
    /** 幂等键（即内存 QueuedMessage.id）：重试换新 id，不复用旧键 */
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    /** PENDING / FAILED（SUCCESS 即删除，不落库） */
    @ColumnInfo(name = "status") val status: String = STATUS_PENDING,
    @ColumnInfo(name = "error") val error: String? = null,
    /** 纯文本内容：lyfclaw 轮次只送 text（UIMessagePart 序列化成本高且语音/附件轮不走 outbox） */
    @ColumnInfo(name = "text") val text: String,
    /** false = 仅入会话不入排队的旁路消息（answer=false），恢复时同样旁路 */
    @ColumnInfo(name = "answer") val answer: Boolean = true,
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_FAILED = "FAILED"

        fun pending(
            id: String,
            conversationId: String,
            text: String,
            answer: Boolean,
        ) = OutboxMessageEntity(
            id = id,
            conversationId = conversationId,
            text = text,
            answer = answer,
            status = STATUS_PENDING,
        )
    }
}
