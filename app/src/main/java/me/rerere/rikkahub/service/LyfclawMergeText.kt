package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * Lyfclaw 快照补尾 / 尾段去重 / 增量合并三条路径共用的**文本归一化与同一性判定**。
 *
 * 钉住事故（2026-12-10）：出站回复带时间前置行 `⏱ HH:MM | 耗时`
 * （`handlers/wecom_reply.py::format_time_header`，由 `wecom_stream_finish` 以
 * `header + "\n\n" + 正文` 拼接），而**落库文本不含它**。原先
 * `lyfclawNeedsLocalTail` 用精确集合成员判定、`lyfclawLocalTailNodes` 用精确相等去重，
 * 两侧文本恒不相等（实测 81 字正文 vs 95 字出站文本，差 14 = 前置 12 字 + 2 换行），
 * 于是每次 sync 都判定「快照滞后」并追加一遍本地尾段；空文本的纯工具卡又被无条件保留，
 * 单个节点累积到 8 条。会话流重连 14 次即重复 14 轮。
 *
 * 这里把口径收敛成单一实现，三条路径都必须走它，避免再次分裂。
 */
internal object LyfclawMergeText {

    /**
     * 出站时间前置行。允许 ⏱ 后跟变体选择符（U+FE0F），耗时部分整行吃掉。
     * 锚定行首且非 MULTILINE，故只剥开头一处，不动正文。
     */
    private val TIME_HEADER = Regex("^⏱[\\uFE0F]?\\s*\\d{1,2}:\\d{2}\\s*\\|[^\\n]*\\n+")

    private val WHITESPACE = Regex("\\s+")

    /** 剥时间前置 + 去全部空白。比对前两侧都必须过这一道。 */
    fun normalize(text: String): String =
        text.replace(TIME_HEADER, "").replace(WHITESPACE, "")

    /**
     * 两段**已归一化**文本是否视为同一条消息：相等，或足够长（>=12）时双向包含。
     * 长度门槛避免短提醒（「好的」「已完成」）被误判成同一条。
     */
    fun isSame(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return a == b || (a.length >= 12 && b.length >= 12 && (a.contains(b) || b.contains(a)))
    }

    /**
     * 空文本消息（纯工具卡）的结构签名：role + 工具调用 id 列表。
     * 无工具 id → 空串，调用方应保留该消息（无法区分，宁可多留不误删）。
     */
    fun toolSignature(msg: UIMessage): String {
        val ids = msg.parts.filterIsInstance<UIMessagePart.Tool>()
            .joinToString(",") { it.toolCallId }
        return if (ids.isEmpty()) "" else "${msg.role}|$ids"
    }

    /** 消息正文（归一化）：与调用方 [normalize] + 文本拼接口径一致。 */
    fun messageText(msg: UIMessage): String =
        normalize(msg.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })

    /** 推理正文（归一化）。推理是同一节点的累计输出，跨帧会单调增长。 */
    fun reasoningText(msg: UIMessage): String =
        normalize(msg.parts.filterIsInstance<UIMessagePart.Reasoning>().joinToString("") { it.reasoning })

    fun toolIds(msg: UIMessage): Set<String> =
        msg.parts.filterIsInstance<UIMessagePart.Tool>().map { it.toolCallId }.toSet()

    /** 媒体 part 的稳定签名（type + url），同一媒体经多路送达时按此去重。 */
    fun mediaSignatures(parts: List<UIMessagePart>): List<String> = parts.mapNotNull { part ->
        when (part) {
            is UIMessagePart.Image -> "image:${part.url}"
            is UIMessagePart.Video -> "video:${part.url}"
            is UIMessagePart.Audio -> "audio:${part.url}"
            is UIMessagePart.Document -> "document:${part.url}"
            else -> null
        }
    }

    fun mediaSignature(parts: List<UIMessagePart>): String =
        mediaSignatures(parts).sorted().joinToString("|")

    /**
     * 尾段判重：候选消息是否与尾段某条 assistant 消息是**同一轮同一节点的重复帧**。
     *
     * 钉住事故（2026-12-18）：`node_update` 每帧用 `_now_iso()` 重新生成 `createdAt`，
     * 时间水位挡不住重放；原尾段去重只比文本/媒体，纯工具帧、纯推理帧、工具+短文本
     * 累积帧没有可比较的内容，于是每帧追加一条 → 「同一条出现多次」。
     *
     * 判重口径（任一命中即视为重复）：
     * - 工具调用 id 有交集：toolCallId 全局唯一，跨帧重叠只可能是同一节点；
     * - 正文按 [isSame]（短文本不靠包含关系误判）；
     * - 推理按双向包含：同一节点的推理只增不减；
     * - 媒体 URL 有交集：候选可能只比尾段多出后到的媒体，整串签名相等会漏判。
     */
    fun isDuplicateOf(candidate: UIMessage, tail: UIMessage): Boolean {
        val candidateTools = toolIds(candidate)
        if (candidateTools.isNotEmpty() && candidateTools.any { it in toolIds(tail) }) return true
        if (isSame(messageText(candidate), messageText(tail))) return true
        val candidateReasoning = reasoningText(candidate)
        if (candidateReasoning.isNotEmpty()) {
            val tailReasoning = reasoningText(tail)
            if (tailReasoning.isNotEmpty() &&
                (candidateReasoning.contains(tailReasoning) ||
                    tailReasoning.contains(candidateReasoning))
            ) {
                return true
            }
        }
        val candidateMedia = mediaSignatures(candidate.parts)
        if (candidateMedia.isNotEmpty()) {
            val tailMedia = mediaSignatures(tail.parts).toSet()
            if (candidateMedia.any { it in tailMedia }) return true
        }
        return false
    }
}
