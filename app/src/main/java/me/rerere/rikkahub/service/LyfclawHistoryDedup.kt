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
 *
 * **保留策略（2026-12-19 修「只有回答没有问题」）**：同一签名在多个会话有副本时，
 * 副本归属**最后一个**（按会话最新 epoch）会话——历史会话常有「旧裸键 fork → 新 #键」
 * 两份（grp / dm 各一组），旧副本消息时间早，原先「保留先见者」恒保留旧副本、删掉
 * 新副本里的真实活跃提问（「在吗」「今天北京天气」这类短问题最易撞文本），同步完成
 * 整段替换后窗口 user 剩不到一半。改为按会话最新 epoch 选归属，旧副本的重复行被删、
 * 新副本保留；会话内重复是真实发言不受影响。
 */
internal data class SessionMessage(
    val sessionId: String,
    val index: Int,
    val epoch: Double,
    val message: UIMessage,
    val identity: LyfclawMessageIdentity? = null,
)

internal object LyfclawHistoryDedup {

    fun dedupAndSort(
        items: List<SessionMessage>,
        textOf: (UIMessage) -> String,
        mediaSigOf: (List<UIMessagePart>) -> String,
        log: (String) -> Unit = {},
    ): List<SessionMessage> {
        // 每个会话的最新 epoch：签名撞车时副本归属更新的一方。
        val sessionNewest = HashMap<String, Double>()
        for (item in items) {
            val cur = sessionNewest[item.sessionId]
            if (cur == null || item.epoch > cur) sessionNewest[item.sessionId] = item.epoch
        }
        // 归属排序：会话最新 epoch 降序 + 会话内 (epoch, index) 升序——保证「新副本
        // 先见、旧副本后见」，first-wins 落在新副本上。
        val bySessionNewest = items.sortedWith(
            compareByDescending<SessionMessage> { sessionNewest[it.sessionId] ?: 0.0 }
                .thenBy { it.epoch }
                .thenBy { it.sessionId }
                .thenBy { it.index },
        )
        // 第一遍：按「新会话优先」的顺序登记每个签名的归属会话。
        // 身份裁决（任务 rikka-identity-dedup S3）：签名撞车时**同身份（同 DB 行/
        // 同 node）**才是「同一消息的副本」，按会话活跃度归属；身份不同（各自真实
        // 发言，如连问两遍、不同会话里的同名问题）一律保留——内容签名只用于发现
        // 候选，不构成删除依据（"Equal text is not message identity"）。
        // 无身份行退化回旧行为（按签名归属），不引入新删除路径。
        class SigOwner(var sessionId: String, val identity: LyfclawMessageIdentity?)
        val sigOwner = HashMap<String, SigOwner>()
        val identityOwner = HashMap<LyfclawMessageIdentity, String>()
        for (item in bySessionNewest) {
            val sig = signature(item.message, textOf, mediaSigOf) ?: continue
            val id = item.identity
            if (id != null) {
                // 身份已登记给别的会话 = 同一 DB 行的跨会话副本 → 副本归属裁决
                val ownerById = identityOwner[id]
                if (ownerById == null) {
                    identityOwner[id] = item.sessionId
                    sigOwner[sig] = SigOwner(item.sessionId, id)
                } else if (sigOwner[sig] == null || sigOwner[sig]!!.sessionId == ownerById) {
                    sigOwner[sig] = SigOwner(ownerById, id)
                }
                continue
            }
            if (sig !in sigOwner) sigOwner[sig] = SigOwner(item.sessionId, null)
        }
        // 第二遍：输出按时间线稳定排序。保留条件：
        // - 无签名 → 保留；
        // - 候选有身份：身份归属本会话 → 保留；身份没登记（先见者无身份被身份行
        //   覆盖签名的反例）→ 保留（证据不足不删）；身份归属他会话 → 该行是旧副本，
        //   park 记账后由归属方代表同一身份；
        // - 候选无身份但签名登记方带身份（旧副本无 id、新副本有 id 等）→ 保留
        //   （宁可多留，不猜）。
        return items
            .sortedWith(compareBy({ it.epoch }, { it.sessionId }, { it.index }))
            .filter { item ->
                val sig = signature(item.message, textOf, mediaSigOf) ?: return@filter true
                val owner = sigOwner[sig] ?: return@filter true
                val id = item.identity
                if (id != null) {
                    val owned = identityOwner[id] == item.sessionId
                    if (!owned) {
                        log("history-dedup: 副本让位 sig=$sig identity=$id 保留会话=${identityOwner[id]}")
                    }
                    owned
                } else {
                    // 无身份候选：仅当签名归属也无身份（双方都退化为内容签名）时沿用旧裁决
                    owner.identity == null && owner.sessionId == item.sessionId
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
