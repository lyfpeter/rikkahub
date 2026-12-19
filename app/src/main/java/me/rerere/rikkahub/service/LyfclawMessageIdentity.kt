package me.rerere.rikkahub.service

import kotlin.uuid.Uuid

/**
 * lyfclaw 同步消息的**持久身份**（2026-12-19 任务 rikka-identity-dedup，openclaw 对齐：
 * "Equal text is not message identity"）。
 *
 * 两套上游 id 体系（P0 调研实证，见任务 design.md）：
 * - 快照（A 域）：`msg_<DB local id>` 全局唯一（414 条跨会话零撞、重复副本区间不相交）；
 * - 实时帧（B 域）：`node_update` 的 node id `node_<conv_id>_<seq>`，消息 id 是
 *   `msg_user_0`/`msg_assistant_0`（turn_seq 恒 0，仅轮内有效，不能当全局身份）。
 *
 * 使用纪律：
 * - **身份相等才判同一**；身份不同（或其一缺失）时**不得**按内容合并删除——内容签名
 *   只作为无身份时的回退判重（12-18 / 12-19 两次「误删 user 提问」事故的根因）。
 * - id 形状漂移（未来服务端改格式）：解析返回 null 当「无身份」走回退，不抛异常。
 */
internal data class LyfclawMessageIdentity(
    /** 身份域：A 域快照行 / A 域 node 聚合 / B 域实时帧 node。 */
    val kind: Kind,
    /** 域内唯一键。 */
    val key: String,
    /** SNAPSHOT_ROW / NODE_AGG 的成员 DB 行 id 集合（NODE_AGG 用于同 node 重拉一致性校验）。 */
    val memberRowIds: Set<Long> = emptySet(),
) {
    enum class Kind { SNAPSHOT_ROW, NODE_AGG, REALTIME_NODE }

    /** 跨域不可比：B 域与 A 域即使 key 碰巧同形也不是同一身份。 */
    fun sameAs(other: LyfclawMessageIdentity?): Boolean {
        if (other == null) return false
        return kind == other.kind && key == other.key
    }
}

internal object LyfclawMessageIdParser {

    private val SNAPSHOT_ROW = Regex("^msg_(\\d+)$")
    private val REALTIME_MSG = Regex("^msg_(user|assistant)_\\d+$")
    private val NODE_ID = Regex("^node_(.+)_(\\d+)$")

    /**
     * 快照消息 id（`msg_<local id>`）→ SNAPSHOT_ROW 身份；
     * 实时帧消息 id（`msg_user_N`，turn_seq 无全局意义）→ null（不能当身份）。
     */
    fun fromMessageId(raw: String?): LyfclawMessageIdentity? {
        val id = raw?.trim().orEmpty()
        if (id.isEmpty()) return null
        if (REALTIME_MSG.matches(id)) return null
        val m = SNAPSHOT_ROW.matchEntire(id) ?: return null
        val row = m.groupValues[1].toLongOrNull() ?: return null
        return LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:$row", setOf(row))
    }

    /**
     * node id → 域内 node 身份。`source=REALTIME` 时（node_update 帧 / direct 流）走
     * REALTIME_NODE（B 域）；快照侧走 NODE_AGG（A 域，node 重拉 key 稳定）。
     */
    fun fromNodeId(raw: String?, source: NodeSource): LyfclawMessageIdentity? {
        val id = raw?.trim().orEmpty()
        if (id.isEmpty()) return null
        val m = NODE_ID.matchEntire(id) ?: return null
        val (convPart, seq) = m.groupValues[1] to m.groupValues[2]
        if (convPart.isEmpty() || seq.isEmpty()) return null
        val kind = when (source) {
            NodeSource.REALTIME -> LyfclawMessageIdentity.Kind.REALTIME_NODE
            NodeSource.SNAPSHOT -> LyfclawMessageIdentity.Kind.NODE_AGG
        }
        return LyfclawMessageIdentity(kind, "node:$convPart:$seq")
    }
}

/** node id 来源域：实时帧（node_update / done）vs 历史快照。 */
internal enum class NodeSource { REALTIME, SNAPSHOT }

/**
 * 聚合候选（任务 rikka-identity-dedup）：`(epoch, message)` 的升级载体，
 * 额外携带持久身份。历史调用点用 `.toPairCompat()` 平滑迁移。
 */
internal data class LyfclawCandidate(
    val epoch: Double,
    val message: me.rerere.ai.ui.UIMessage,
    val identity: LyfclawMessageIdentity? = null,
) {
    fun toPairCompat(): Pair<Double, me.rerere.ai.ui.UIMessage> = epoch to message

    /**
     * 稳定 UI key（任务 openclaw-android-render-research P1）：有身份时用身份派生
     * UUIDv5 风格 id（同一条消息跨多次同步/重拉 key 不变），LazyColumn 的
     * `itemsIndexed(key=node.id)` 不再因 `Uuid.random()` 每次重建而整列重组、
     * 丢滚动位置与项动画（openclaw 同思路：chatTimelineItemKey = "message:${id}"，
     * ChatTimeline.kt:462）。无身份保持原 id（不猜）。
     */
    fun withStableId(): LyfclawCandidate {
        val ident = identity ?: return this
        val seed = when {
            ident.kind == LyfclawMessageIdentity.Kind.SNAPSHOT_ROW && ident.memberRowIds.size == 1 ->
                "lyfclaw-snapshot-row:" + ident.memberRowIds.single()
            ident.kind == LyfclawMessageIdentity.Kind.NODE_AGG ||
                ident.kind == LyfclawMessageIdentity.Kind.REALTIME_NODE ->
                "lyfclaw-node:" + ident.kind.name + ":" + ident.key
            else -> return this
        }
        val stable = Uuid.parse(
            java.util.UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8)).toString(),
        )
        return copy(message = message.copy(id = stable))
    }
}

/** 快照时间线项的稳定化：身份派生 id（无身份不动）。 */
internal fun SessionMessage.withStableId(): SessionMessage = copy(message = message.copy(
    id = LyfclawCandidate(0.0, message, identity).withStableId().message.id.takeIf {
        identity != null
    } ?: message.id,
))
