package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.ai.ui.UIMessagePart

/**
 * 工具输出的**内联终端框**（任务 openclaw-android-render-research P2，openclaw
 * ChatScreen.kt:2936 CompletedCommandOutput 对齐）。
 *
 * 此前工具输出详情只能点开底部弹层（ModalBottomSheet）；openclaw 的取舍是
 * 展开步骤后**就地给出终端样式框**：等宽小字号、`$` 前缀灰、最大高度内滚，
 * 用户不离开上下文就能看完结果。
 *
 * 只做展示：输入超长文本截断由调用方决定（弹层仍有完整版）；非文本 part 不渲染。
 */
@Composable
internal fun ToolTerminalOutput(
    parts: List<UIMessagePart>,
    modifier: Modifier = Modifier,
) {
    val text = remember(parts) {
        parts.filterIsInstance<UIMessagePart.Text>()
            .joinToString("\n") { it.text }
            .trim()
    }
    ToolTerminalOutput(text = text, modifier = modifier)
}

@Composable
internal fun ToolTerminalOutput(
    text: String,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = 16.sp,
) {
    if (text.isBlank()) return
    val mono = LocalTextStyle.current.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = lineHeight,
    )
    val prefixColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(text = "$ ", style = mono, color = prefixColor)
        Spacer(Modifier.width(0.dp))
        Text(
            text = text,
            style = mono,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}
