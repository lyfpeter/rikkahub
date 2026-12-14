package me.rerere.ai.ui.projection

/**
 * 活动摘要行（M3-b 的纯文案部分；节律状态机在 ChatEventProjector 内，另批接线）。
 *
 * 高频工具轮不逐卡刷屏（「走马灯」问题），live 时只显示一行动态摘要：
 *
 * ```
 * ● 正在搜索代码库…（已完成 3 步）   ← 进行中
 * ● 完成 12 步：read×5 grep×4 bash×3 · 失败 1 · 用时 45s   ← 终态收尾
 * ```
 */
data class ActivityHeadline(
    val text: String,
    /** 状态：进行中 / 终态（渲染层决定状态点样式；文案已含步数统计） */
    val isFinal: Boolean,
) {
    companion object {
        const val LISTED_TOOLS = 3

        /**
         * 从当前轮的卡片序列生成摘要文案（纯函数，可 JVM 单测）。
         *
         * @param latestDisplayName 最新到达卡片的展示名（驱动「正在做 X」的措辞）
         */
        fun fromCards(cards: List<ToolCard>, latestDisplayName: String?): ActivityHeadline {
            if (cards.isEmpty()) {
                return ActivityHeadline("正在思考…", isFinal = false)
            }
            val hasRunning = cards.any { it.status == ToolCardStatus.Running }
            if (hasRunning) {
                val done = cards.count { it.status.isTerminal }
                val suffix = if (done > 0) "（已完成 $done 步）" else ""
                return ActivityHeadline("正在${latestDisplayName ?: cards.last().displayName}…$suffix", isFinal = false)
            }
            // 终态收尾：按工具聚合 topN + 失败数
            val byTool = cards.groupBy { it.displayName }
                .map { (name, group) -> name to group.size }
                .sortedByDescending { it.second }
            val top = byTool.take(LISTED_TOOLS).joinToString(" ") { (name, count) ->
                if (count > 1) "$name×$count" else name
            }
            val rest = byTool.size - LISTED_TOOLS
            val restSuffix = if (rest > 0) " +$rest" else ""
            val failed = cards.count { it.status.isFailure }
            val failedSuffix = if (failed > 0) " · 失败 $failed" else ""
            return ActivityHeadline(
                "完成 ${cards.size} 步：$top$restSuffix$failedSuffix",
                isFinal = true,
            )
        }
    }
}
