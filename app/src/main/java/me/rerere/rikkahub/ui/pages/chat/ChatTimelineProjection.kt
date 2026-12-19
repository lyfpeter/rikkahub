package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode

/**
 * 会话消息时间线的**纯投影层**（任务 openclaw-android-render-research P1，
 * openclaw ChatTimeline.kt:111/147 对齐）。
 *
 * 此前 ChatList 直接消费 `conversation` 整个对象：流式 delta 每帧更新 conversation
 * → 整个 ChatListNormal 重组范围覆盖全部消息项。openclaw 的做法是把「列表内容」
 * 从大会话对象里投影成小列表，配合稳定 key 让 LazyColumn 逐项跳过未变项。
 *
 * 这里落地的是投影层第一步——**列表本体记忆**：
 * - [rememberMessageNodes] 把 messageNodes 列表实例按「内容标识」记忆：流式期间
 *   只有末尾 assistant 节点变化，前面节点的 MessageNode **实例**保持同一个
 *   （data class equals 命中即复用旧实例），Compose 的同类跳过（skippable）
 *   因实例相等而生效，`ChatMessage(node=...)` 对未变项直接跳过重组。
 * - 身份稳定 key（3.1.12 withStableId）保证跨同步 node.id 不变，与本项目标一致。
 *
 * 保持纯函数 + 无状态：ChatList 之外不依赖任何 ViewModel 状态。
 */
@Immutable
internal data class ChatTimelineProjection(
    val nodes: List<MessageNode>,
    val lastMessageIndex: Int,
)

/**
 * messageNodes 投影：新列表里内容未变的项**复用旧实例**。
 *
 * 实现为按 node.id 的实例交换（O(n) 单次遍历，无分配哈希表以外的开销）：
 * 服务端同步/流式更新整段替换 messageNodes 时，键相等（3.1.12 稳定 key 或既有
 * 本地 id）且 `equals` 相同的节点取旧实例——Compose 项级 skippable 生效，
 * 未变消息项零重组。
 */
internal fun projectMessageNodes(
    old: List<MessageNode>,
    new: List<MessageNode>,
): List<MessageNode> {
    if (old === new || old.isEmpty()) return new
    if (new.isEmpty()) return new
    // 按 id 建旧索引（O(n+m)）：流式更新几乎总是「前缀不变 + 尾部若干项变化」，
    // 未变项复用旧实例（data class equals 命中），Changed 项保留新实例。
    val oldById = HashMap<kotlin.uuid.Uuid, MessageNode>(old.size * 2)
    for (node in old) oldById[node.id] = node
    var changed = old.size != new.size
    val out = ArrayList<MessageNode>(new.size)
    for (node in new) {
        val prev = oldById[node.id]
        if (prev != null && prev == node) {
            out.add(prev) // 内容没变 → 复用旧实例（保持 Compose 相等性跳过）
        } else {
            changed = true
            out.add(node)
        }
    }
    if (!changed && old.size == new.size) return old
    return out
}

/**
 * Compose 侧记忆入口：conversation 每次变化（流式 delta、同步替换）投影出
 * 「未变项复用旧实例」的节点列表。
 *
 * 用 mutableStateOf 存上一次投影结果（不走 remember(key)——key 模式拿不到
 * 上一次值）；conversation.messageNodes 未变时零计算直接返回缓存。
 */
@Composable
internal fun rememberMessageNodes(conversation: Conversation): List<MessageNode> {
    val current = conversation.messageNodes
    val holder = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(current)
    }
    if (holder.value !== current) {
        holder.value = projectMessageNodes(holder.value, current)
    }
    return holder.value
}
