package me.rerere.ai.ui.projection

/**
 * headline 节律状态机（M3-b）：hold-pending-reveal 三态，防高频工具「走马灯」。
 *
 * 新卡到达不立即替换 headline，而是进入 Candidate 待决；满足任一才 Reveal：
 * 1. Held 当前已展示 ≥ [revealMinMs]（阈值节流，默认 1500ms）
 * 2. 候选��态为失败/中断（失败直显，不压制）
 * 3. 轮结束（强制 Reveal 固定终态）
 * 历史/折叠展开视图绕过状态机直显全部卡片（[bypass]）。
 *
 * 虚拟时钟：`advance(nowMs)` 由调用方驱动时间，单测零 sleep（无协程阻塞）。
 */
class HeadlineStateMachine(
    private val revealMinMs: Long = DEFAULT_REVEAL_MIN_MS,
) {
    /** Held：当前 headline 展示的卡；revealAt = 允许下次 reveal 的最早时刻 */
    private data class Held(val card: ToolCard, val revealAt: Long)

    private var held: Held? = null
    private var candidate: ToolCard? = null

    val hasCandidate: Boolean get() = candidate != null

    /**
     * 新卡到达。返回是否应触发一次 headline 重算（reveal 发生时 true）。
     * @param nowMs 当前虚拟时钟
     */
    fun onCard(card: ToolCard, nowMs: Long): Boolean {
        val current = held
        // 失败直显：失败/中断候选不被节流，立即替换
        if (card.status.isFailure) {
            held = Held(card, nowMs + revealMinMs)
            candidate = null
            return true
        }
        if (current == null) {
            held = Held(card, nowMs + revealMinMs)
            return true
        }
        // 阈值内到达：挂 Candidate 待决（后到覆盖先到——headline 永远追最新动作）
        if (nowMs < current.revealAt) {
            candidate = card
            return false
        }
        held = Held(card, nowMs + revealMinMs)
        candidate = null
        return true
    }

    /**
     * 时钟推进：阈值到点后让 Candidate 转正。
     * 流式期间由渲染帧高频驱动；reveal 发生返回 true。
     */
    fun advance(nowMs: Long): Boolean {
        val current = held ?: return false
        val pending = candidate ?: return false
        if (nowMs < current.revealAt) return false
        held = Held(pending, nowMs + revealMinMs)
        candidate = null
        return true
    }

    /**
     * 轮结束（Done/Cancelled）：强制 Reveal 最新卡片，进入固定收尾态。
     * 之后 [onCard]/[advance] 不再改变输出（终态锁定）。
     */
    fun onTurnEnd(finalCard: ToolCard?): Boolean {
        val target = candidate ?: finalCard ?: latest()
        candidate = null
        return if (target != null) {
            val changed = held?.card != target
            held = Held(target, Long.MAX_VALUE) // 终态：reveal 永不再放行
            changed
        } else {
            false
        }
    }

    /** 历史视图绕过：直接以给定卡作终态（不参与节律）。 */
    fun bypass(cards: List<ToolCard>): Boolean {
        val target = cards.lastOrNull() ?: return false
        held = Held(target, Long.MAX_VALUE)
        candidate = null
        return true
    }

    /** 当前应展示的卡（Held；无卡为 null）。 */
    fun revealedCard(): ToolCard? = held?.card

    fun latest(): ToolCard? = candidate ?: held?.card

    /** 终态锁定后（revealAt == MAX）不再节流。 */
    fun isLocked(): Boolean = held?.revealAt == Long.MAX_VALUE

    companion object {
        const val DEFAULT_REVEAL_MIN_MS = 1500L
    }
}
