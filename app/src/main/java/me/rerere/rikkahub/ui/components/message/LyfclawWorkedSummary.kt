package me.rerere.rikkahub.ui.components.message

import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.ToolPartStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.time.Duration

/**
 * 历史助手轮的「工作摘要」统计。
 *
 * 只统计当前消息契约里真实存在的信息：工具数、消息墙钟耗时（或工具执行耗时回退）、
 * 以及 denied / interrupted / failed 三类异常。异常计数互斥，优先级
 * denied > interrupted > failed，避免同一工具重复计入。
 */
data class LyfclawWorkedStats(
    val durationSeconds: Long?,
    val toolCount: Int,
    val failed: Int,
    val interrupted: Int,
    val denied: Int,
)

fun buildLyfclawWorkedStats(message: UIMessage): LyfclawWorkedStats? {
    val tools = message.parts.filterIsInstance<UIMessagePart.Tool>()
    if (tools.isEmpty()) return null

    var failed = 0
    var interrupted = 0
    var denied = 0
    tools.forEach { tool ->
        when {
            tool.approvalState is ToolApprovalState.Denied -> denied++
            tool.status == ToolPartStatus.INTERRUPTED -> interrupted++
            tool.status == ToolPartStatus.FAILED -> failed++
        }
    }

    return LyfclawWorkedStats(
        durationSeconds = workedDurationSeconds(message, tools),
        toolCount = tools.size,
        failed = failed,
        interrupted = interrupted,
        denied = denied,
    )
}

/** 优先消息 wall clock，其次各工具真实执行耗时累计；都不可得返回 null。 */
private fun workedDurationSeconds(
    message: UIMessage,
    tools: List<UIMessagePart.Tool>,
): Long? {
    message.finishedAt?.let { finishedAt ->
        val millis = Duration.between(
            message.createdAt.toJavaLocalDateTime(),
            finishedAt.toJavaLocalDateTime(),
        ).toMillis()
        val seconds = millis / 1000
        if (seconds > 0) return seconds
    }

    var totalMillis = 0L
    tools.forEach { tool ->
        val startedAt = tool.startedAt ?: return@forEach
        val finishedAt = tool.finishedAt ?: return@forEach
        val millis = (finishedAt - startedAt).inWholeMilliseconds
        if (millis > 0) totalMillis += millis
    }
    return (totalMillis / 1000).takeIf { it > 0 }
}
