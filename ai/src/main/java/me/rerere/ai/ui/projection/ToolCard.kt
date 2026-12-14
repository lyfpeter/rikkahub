package me.rerere.ai.ui.projection

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessagePart

/**
 * 工具卡的**展示投影**（M3-a）。
 *
 * 执行事实源是 [UIMessagePart.Tool]——本类只是从 part 派生的展示快照：
 * 投影可随时从 part 重建，part 永不被投影反写。
 */
data class ToolCard(
    /** 对应 UIMessagePart.Tool.toolCallId */
    val toolCallId: String,
    /** 原始工具名（如 `bash`） */
    val toolName: String,
    /** metadata.displayName 中文标签（服务端已带；缺省回落 toolName） */
    val displayName: String,
    val status: ToolCardStatus,
    /** input 截断单行预览 */
    val inputPreview: String,
    /** output text part 拼接截断预览（无输出为 null） */
    val outputPreview: String?,
    /** 待用户审批（强制可见，不参与折叠） */
    val isPendingApproval: Boolean,
    /** 详情可用（点开看 ToolUIRegistry 全量卡片） */
    val hasDetail: Boolean,
) {
    companion object {
        const val PREVIEW_MAX_CHARS = 120

        /** 从执行 part 派生展示投影；part 不变则投影不变（纯函数）。 */
        fun fromPart(part: UIMessagePart.Tool): ToolCard {
            val outputText = part.output
                .filterIsInstance<UIMessagePart.Text>()
                .joinToString("\n") { it.text }
                .takeIf { it.isNotBlank() }
            return ToolCard(
                toolCallId = part.toolCallId,
                toolName = part.toolName,
                displayName = part.displayNameOrNull() ?: part.toolName,
                status = ToolCardStatus.fromPartStatus(part.status),
                inputPreview = part.input.toSingleLinePreview(),
                outputPreview = outputText?.toSingleLinePreview(),
                isPendingApproval = part.isPending,
                hasDetail = part.isExecuted || part.input.isNotBlank(),
            )
        }

        /** 未知 part type 的兜底卡：不丢帧（M3-e），计数上报后仍可见。 */
        fun unknownPart(rawType: String, partIndex: Int): ToolCard = ToolCard(
            toolCallId = "unknown-$partIndex",
            toolName = rawType,
            displayName = rawType,
            status = ToolCardStatus.UnknownPart,
            inputPreview = "",
            outputPreview = null,
            isPendingApproval = false,
            hasDetail = false,
        )

        private fun String.toSingleLinePreview(): String {
            val single = lineSequence().firstOrNull { it.isNotBlank() } ?: ""
            return if (single.length > PREVIEW_MAX_CHARS) {
                single.take(PREVIEW_MAX_CHARS) + "…"
            } else {
                single
            }
        }

        private fun UIMessagePart.Tool.displayNameOrNull(): String? =
            metadata?.get("displayName")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }
}

/** 工具卡展示状态（从 [ToolPartStatus] 归一；UnknownPart 为投影层兜底态）。 */
enum class ToolCardStatus {
    Running,
    Ok,
    Failed,
    Interrupted,

    /** 未知 part type 的兜底卡（M3-e 不丢帧） */
    UnknownPart;

    val isTerminal: Boolean
        get() = this == Ok || this == Failed || this == Interrupted

    val isFailure: Boolean
        get() = this == Failed || this == Interrupted

    companion object {
        fun fromPartStatus(status: String): ToolCardStatus = when (status) {
            ToolPartStatus.RUNNING -> Running
            ToolPartStatus.OK -> Ok
            ToolPartStatus.FAILED -> Failed
            ToolPartStatus.INTERRUPTED -> Interrupted
            else -> Ok // 缺省视为成功（对齐 Tool.isServerFailed 的旧数据兼容口径）
        }
    }
}
