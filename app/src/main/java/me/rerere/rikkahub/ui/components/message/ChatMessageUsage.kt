package me.rerere.rikkahub.ui.components.message

import kotlinx.datetime.toJavaLocalDateTime
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage
import java.time.Duration

/**
 * 消息用量统计（NerdLine 与 Message Info 共用，避免两套算法漂移）。
 *
 * [total] 是多步累计 usage，[lastUsage] 是最后一次请求自己的 usage（上下文占用和缓存
 * 命中以它为准）。耗时优先模型记录的 [UIMessage.generationTimeMs]，旧消息回退
 * [UIMessage.createdAt] → [UIMessage.finishedAt] 的墙钟。
 */
internal data class MessageUsageStats(
    val total: TokenUsage,
    val lastUsage: TokenUsage,
    val steps: Int,
    val contextTokens: Int,
    val durationMillis: Long?,
    val tps: Float?,
)

internal fun UIMessage.messageUsageStats(): MessageUsageStats? {
    val usage = usage ?: return null
    val last = lastRequestUsage() ?: usage
    val durationMillis = finishedAt?.let { finishedAt ->
        generationTimeMs ?: Duration.between(
            createdAt.toJavaLocalDateTime(),
            finishedAt.toJavaLocalDateTime(),
        ).toMillis()
    }?.takeIf { it > 0 }
    return MessageUsageStats(
        total = usage,
        lastUsage = last,
        steps = stepCount ?: 1,
        contextTokens = last.promptTokens + last.completionTokens,
        durationMillis = durationMillis,
        tps = durationMillis?.let { usage.completionTokens.toFloat() / it * 1000 },
    )
}
