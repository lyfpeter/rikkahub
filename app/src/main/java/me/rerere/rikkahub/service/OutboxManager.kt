package me.rerere.rikkahub.service

import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.dao.OutboxMessageDAO
import me.rerere.rikkahub.data.db.entity.OutboxMessageEntity

/** 失败停牌消息的 UI 投影（id = 原 outbox 幂等键，重试清行后新发送生成新键）。 */
data class OutboxFailedItem(
    val id: Uuid,
    val text: String,
    val answer: Boolean,
    val error: String?,
    val createdAt: Long,
)


/**
 * 持久发件箱（persistent outbox）：
 * enqueue 时落库 → 派发成功删除；失败停为 FAILED 供手动/下次进会话重试。
 *
 * 语义（对齐 openclaw ChatCommandOutbox 的裁决，适配 rikka 单层队列）：
 * - **投递结果未知 ≠ 失败重放**：SSE 中途断掉时后端可能已经开跑，自动重发会造成
 *   重复轮次——所以掉线即停 FAILED，把「要不要重发」的决定留给人；
 * - PENDING 项只在冷启动回灌时回内存队列（App 被杀后未开始派发的消息不丢）；
 * - 幂等键 = 入队 id：重试生成新行（新 id），不复用旧行——幂等是给「同一轮内
 *   channel 层重试」用的，跨轮重试就是新的事实。
 *
 * 与 [MessageQueue] 的关系：MessageQueue 仍是内存态的派发队列（编辑/暂停/旁路消息
 * 都靠它），Outbox 只提供「落库 / 成功删除 / 失败停牌 / 冷启动回灌」四件事。
 */
class OutboxManager(
    private val dao: OutboxMessageDAO,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 查会话+内容对应的当前 PENDING 幂等键（发送时带上，服务端同键去重）。
     * 找不到（已派发完成/无文本）→ null（本轮不去重）。内存查询即可：
     * 键的存活期与派发窗口重合，成功派发后行已删除，同文本再来就是新轮次。
     */
    suspend fun keyFor(conversationId: Uuid, parts: List<UIMessagePart>): String? {
        val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }.trim()
        if (text.isBlank()) return null
        return runCatching {
            dao.listPending().firstOrNull { it.conversationId == conversationId.toString() && it.text == text }?.id
        }.getOrNull()
    }

    /** 入队即落库（PENDING）。answer=false 的旁路消息同样记录，恢复时保持旁路。 */
    fun record(conversationId: Uuid, id: Uuid, text: String, answer: Boolean) {
        scope.launch {
            dao.upsert(
                OutboxMessageEntity.pending(
                    id = id.toString(),
                    conversationId = conversationId.toString(),
                    text = text,
                    answer = answer,
                ),
            )
        }
    }

    /** 派发成功：删除即可（SUCCESS 不落库，表里只有未决与失败）。 */
    fun markDelivered(id: Uuid) {
        scope.launch {
            dao.deleteById(id.toString())
        }
    }

    /**
     * 派发失败：停为 FAILED 永不自动重放（[reason] 给 UI 看）。
     * 结果未知（SSE 断流）与确定性失败都走这里——区分是人的事。
     */
    fun markFailed(id: Uuid, reason: String?) {
        scope.launch {
            dao.markFailed(id.toString(), reason?.take(200))
        }
    }

    /** FAILED 行清掉（UI 用户点了重试/放弃后调用；重试本身 = 重新 sendMessage 落新行）。 */
    fun clearFailed(id: Uuid) {
        scope.launch {
            dao.deleteById(id.toString())
        }
    }

    fun deleteByConversation(conversationId: Uuid) {
        scope.launch {
            dao.deleteByConversation(conversationId.toString())
        }
    }

    /** 某会话的未决（PENDING）消息——恢复与 UI 横幅用。 */
    fun pendingOf(conversationId: Uuid): Flow<List<OutboxMessageEntity>> =
        dao.listByConversation(conversationId.toString()).map { list ->
            list.filter { it.status == OutboxMessageEntity.STATUS_PENDING }
        }

    /** 某会话的失败停牌消息——重试横幅用。 */
    fun failedOf(conversationId: Uuid): Flow<List<OutboxMessageEntity>> =
        dao.listByConversation(conversationId.toString()).map { list ->
            list.filter { it.status == OutboxMessageEntity.STATUS_FAILED }
        }

    /** 失败停牌消息的 UI 投影流（不把 Room entity 泄出 service 层）。 */
    fun failedItemsOf(conversationId: Uuid): Flow<List<OutboxFailedItem>> =
        failedOf(conversationId).map { list ->
            list.mapNotNull { row ->
                val uid = runCatching { Uuid.parse(row.id) }.getOrNull() ?: return@mapNotNull null
                OutboxFailedItem(
                    id = uid,
                    text = row.text,
                    answer = row.answer,
                    error = row.error,
                    createdAt = row.createdAt,
                )
            }
        }

    /**
     * 冷启动回灌：App 启动时把全部 PENDING 排回对应会话的内存队列。
     * 只回灌文本（UIMessagePart 序列化之外的可能带本地附件引用，重启后文件
     * 引用仍有效但保守起见只恢复纯文本内容）；FAILED 不动，等用户裁决。
     */
    fun restorePending(onRestored: (conversationId: Uuid, parts: List<UIMessagePart>, answer: Boolean) -> Unit) {
        scope.launch {
            val pending = runCatching { dao.listPending() }.getOrElse { emptyList() }
            for (row in pending) {
                val convId = runCatching { Uuid.parse(row.conversationId) }.getOrNull() ?: continue
                if (row.text.isBlank()) {
                    // 空文本恢复无意义，直接清行
                    dao.deleteById(row.id)
                    continue
                }
                onRestored(convId, listOf(UIMessagePart.Text(row.text)), row.answer)
            }
        }
    }
}
