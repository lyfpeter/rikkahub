package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.ui.projection.ToolCard
import me.rerere.ai.ui.projection.ToolCardStatus

/**
 * lyfclaw live 轮活动区（M3-c）：live 折叠默认值——headline 摘要行 + 失败/待审批卡直显，
 * 成功卡不逐条出现（走马灯收口）。轮结束投影流清 null 后此处不再渲染，
 * 消息回落既有 ChainOfThought 折叠（历史态 disclosure 由既有组件承担）。
 */
@Composable
fun LyfclawTurnActivity(
    headlineText: String,
    isFinal: Boolean,
    cards: List<ToolCard>,
    modifier: Modifier = Modifier,
    // 群聊：发言人名前缀（1:1 为 null）
    speakerName: String? = null,
) {
    Card(
        modifier = modifier.animateContentSize(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HeadlineRow(
                text = if (speakerName != null) "$speakerName · $headlineText" else headlineText,
                isFinal = isFinal,
            )
            // 直显卡：失败/中断/待审批（openclaw 非对称折叠——坏消息不压制）
            cards.filter { it.status.isFailure || it.isPendingApproval }.forEach { card ->
                ToolCardRow(card)
            }
        }
    }
}

@Composable
private fun HeadlineRow(text: String, isFinal: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isFinal) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        } else {
            val transition = rememberInfiniteTransition(label = "headlineDot")
            val alpha by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
                label = "headlineDotAlpha",
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .alpha(alpha)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToolCardRow(card: ToolCard) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val failed = card.status.isFailure
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(
                    if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    CircleShape,
                ),
        )
        Text(
            text = buildString {
                append(card.displayName)
                when {
                    card.isPendingApproval -> append(" · 等待审批")
                    card.status == ToolCardStatus.Interrupted -> append(" · 已中断")
                    failed -> append(" · 失败")
                }
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (failed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
