package me.rerere.ai.ui.projection

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 聊天投影：渲染层唯一认得的不可变快照。
 *
 * 渲染组件只认 [ProjectionRow] 行类型，永不触碰原始事件 / 原始 parts
 * （分层纪律：事件解析在 ChatService，投影在这里，呈现属 Compose）。
 */
data class ChatProjection(
    val rows: List<ProjectionRow>,
    /**
     * 用户展开/折叠只 bump 版本号，不改数据——投影 memo 按版本失效重算，
     * 避免展开一处导致整列重组（M3-c）。
     */
    val expansionVersion: Long = 0L,
    /** 自增版本：投影内容每次变化 +1，渲染层据此差分 */
    val version: Long = 0L,
)

/** 投影行：一轮 assistant 工作区，或 snapshot 并入的完整历史消息。 */
sealed interface ProjectionRow {
    /**
     * 一轮 assistant 工作区。
     * live 时折叠为 headline 摘要行（失败卡/待审批卡直显）；Done 后转历史折叠态。
     */
    data class TurnRow(
        /** = node_update 的 nodeId（服务端稳定 id，跨 snapshot 对齐） */
        val turnId: String,
        /** 群聊发言人边界（1:1 为 null） */
        val speakerName: String?,
        /** 活动摘要（live 时驱动「一行动态状态」） */
        val headline: ActivityHeadline,
        val cards: List<ToolCard>,
        /** 是否仍在流式生成中（决定折叠默认值：live=摘要，历史=disclosure） */
        val isLive: Boolean,
        /** 非工具 parts（reasoning / 正文 text / 媒体），Done 后即最终正文 */
        val content: List<UIMessagePart>,
        /** headline 状态机当前 Held 卡的 toolCallId（live 节律控制；null=首卡前/历史态） */
        val revealedCardId: String? = null,
    ) : ProjectionRow

    /** 后台轮/snapshot 并入的完整历史消息（正文直显，其 Tool parts 走既有 ChainOfThought 折叠）。 */
    data class HistoryRow(val message: UIMessage) : ProjectionRow
}

/** 本轮新增的卡片（渲染层据此只追加新卡，不整列重排）。 */
data class ProjectorDiff(
    val projectionChanged: Boolean,
    val newCards: List<ToolCard>,
    /** 收集到的未知 part raw type（M3-e 观测：批 4 遇见率上报） */
    val unknownPartTypes: List<String> = emptyList(),
)

/**
 * SSE 事件流 → [ChatProjection] 的单一转换入口（M3 骨架，批 1）。
 *
 * 纯 Kotlin、无 Android 依赖：输入是已解析的 parts（事件→parts 解析仍在
 * ChatService.mapLyfclawNodeParts，本层不动它），JVM 可单测。
 *
 * 节律状态机（hold-pending-reveal）是批 2 的内容；本骨架 headline 直接取最新态，
 * 状态机接口位（[ingestTurnParts] 内注入点）已留好。
 */
class ChatEventProjector(
    private val turnIdSupplier: () -> String = { DEFAULT_TURN_ID },
    private val clock: () -> Long = { 0L },
    private val revealMinMs: Long = HeadlineStateMachine.DEFAULT_REVEAL_MIN_MS,
) {
    private var version = 0L
    private val historyRows = mutableListOf<ProjectionRow>()
    private var currentTurn: MutableTurnRow? = null
    private var latestCardDisplayName: String? = null
    private val headline = HeadlineStateMachine(revealMinMs = revealMinMs)

    private data class MutableTurnRow(
        val turnId: String,
        var speakerName: String? = null,
        var isLive: Boolean = true,
        val cards: MutableList<ToolCard> = mutableListOf(),
        val unknownPartTypes: MutableList<String> = mutableListOf(),
        val content: MutableList<UIMessagePart> = mutableListOf(),
    )

    /**
     * 一轮 node_update parts 到达（每帧全量重建当前轮）。
     *
     * @param turnId 服务端 nodeId；同一轮内的帧共用（跨帧以 toolCallId 幂等去重）
     * @param rawPartTypes 同下标 part 的原始 type（未知 type 在解析层被丢弃也不丢 type 信息）
     */
    fun ingestTurnParts(
        turnId: String?,
        parts: List<UIMessagePart>,
        speakerName: String? = null,
        rawPartTypes: List<String> = emptyList(),
    ): ProjectorDiff {
        var turn = currentTurn ?: MutableTurnRow(turnId ?: turnIdSupplier()).also {
            currentTurn = it
        }
        if (turnId != null && turn.turnId != turnId) {
            // 同一会话内新轮（后台轮完成→用户再发问）：旧轮冻结转历史
            finalizeCurrentTurn(final = true)
            turn = MutableTurnRow(turnId).also { currentTurn = it }
        }
        speakerName?.let { turn.speakerName = it }

        val previousIds = turn.cards.mapTo(mutableSetOf()) { it.toolCallId }
        val newCards = mutableListOf<ToolCard>()
        val unknownTypes = mutableListOf<String>()
        // 解析层丢弃未知 part 时，parts 与 rawPartTypes 下标错位——未知 type 只能按
        // 出现顺序兜底（unknown-N id），保证「不丢帧」的是可见性而非精确配位
        var unknownCounter = turn.cards.count { it.status == ToolCardStatus.UnknownPart }
        parts.forEachIndexed { index, part ->
            when (part) {
                is UIMessagePart.Tool -> ToolCard.fromPart(part).let { card ->
                    if (card.toolCallId.isNotBlank() && card.toolCallId !in previousIds) {
                        newCards += card
                        turn.cards += card
                        latestCardDisplayName = card.displayName
                        headline.onCard(card, clock())
                    } else if (card.toolCallId.isBlank()) {
                        // 快照无 id 的历史工具：顺序兜底，不挤掉既有卡
                        newCards += card
                        turn.cards += card
                    }
                    // 重复 id（running→ok 状态迁移帧）：批 3 接线时按 id 更新状态
                }
                is UIMessagePart.Reasoning, is UIMessagePart.Text,
                is UIMessagePart.Image, is UIMessagePart.Video,
                is UIMessagePart.Audio, is UIMessagePart.Document,
                -> turn.content += part
                else -> {
                    // ServerTool/ToolCall/ToolResult 等非 node_update 形态：不投卡片
                }
            }
        }
        rawPartTypes.forEach { raw ->
            if (raw !in KNOWN_PART_TYPES) {
                unknownTypes += raw
                turn.unknownPartTypes += raw
                turn.cards += ToolCard.unknownPart(raw, unknownCounter++)
            }
        }
        return ProjectorDiff(
            projectionChanged = newCards.isNotEmpty() || unknownTypes.isNotEmpty(),
            newCards = newCards,
            unknownPartTypes = unknownTypes,
        )
    }

    /**
     * headline 节律驱动：渲染帧调用（流式期间 UI 高频帧各调一次）。
     * reveal 发生返回 true（调用方应刷一次投影/重渲染）。
     */
    fun tick(): Boolean = headline.advance(clock())

    /**
     * M3-e 观测：累计未见过的未知 part type（「type → 出现次数」）。
     * 调用方在轮结束/合适时机读取上报；纯读不改状态。
     */
    fun unknownPartTypeCounts(): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        historyRows.forEach { row ->
            (row as? ProjectionRow.TurnRow)?.cards
                ?.filter { it.status == ToolCardStatus.UnknownPart }
                ?.forEach { counts[it.displayName] = (counts[it.displayName] ?: 0) + 1 }
        }
        currentTurn?.unknownPartTypes?.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        return counts
    }

    /** 轮结束（Done/Cancelled）：冻结当前轮为终态（headline 强制 reveal 进入收尾文案）。 */
    fun endTurn(): ChatProjection {
        currentTurn?.let { turn ->
            headline.onTurnEnd(turn.cards.lastOrNull())
            finalizeCurrentTurn(final = true)
        }
        return snapshot()
    }

    /** 后台轮 / snapshot 回拉的完整历史消息并入（不进投影状态机，直通行）。 */
    fun appendHistory(message: UIMessage): ChatProjection {
        historyRows += ProjectionRow.HistoryRow(message)
        version++
        return snapshot()
    }

    fun snapshot(): ChatProjection {
        val rows = mutableListOf<ProjectionRow>()
        rows += historyRows
        currentTurn?.let { turn ->
            rows += turn.toRow(latestCardDisplayName, revealedCard = headline.revealedCard())
        }
        return ChatProjection(rows = rows, version = version)
    }

    /** 用户展开/折叠：只 bump expansionVersion，不动数据。 */
    fun bumpExpansion(): ChatProjection = snapshot().let {
        ChatProjection(rows = it.rows, expansionVersion = it.expansionVersion + 1L, version = version + 1L)
    }

    private fun finalizeCurrentTurn(final: Boolean) {
        val turn = currentTurn ?: return
        historyRows += turn.toRow(latestCardDisplayName, isLive = !final)
        currentTurn = null
        version++
    }

    private fun MutableTurnRow.toRow(
        latestName: String?,
        isLive: Boolean = this.isLive,
        revealedCard: ToolCard? = null,
    ): ProjectionRow.TurnRow {
        // live 态 headline 受节律状态机控制（revealed 卡驱动措辞）；
        // 冻结/历史态绕过节律直出全量文案
        val effectiveLatest = revealedCard?.displayName ?: latestName
        return ProjectionRow.TurnRow(
            turnId = turnId,
            speakerName = speakerName,
            headline = ActivityHeadline.fromCards(cards, effectiveLatest.takeIf { isLive }),
            cards = cards.toList(),
            isLive = isLive,
            content = content.toList(),
            revealedCardId = revealedCard?.toolCallId,
        )
    }

    companion object {
        const val DEFAULT_TURN_ID = "turn-local"

        /** node_update 已知 part type 集合（与服务端 sse_uimessage 契约对齐）。 */
        val KNOWN_PART_TYPES = setOf(
            "text",
            "image",
            "video",
            "audio",
            "document",
            "reasoning",
            "tool",
        )
    }
}
