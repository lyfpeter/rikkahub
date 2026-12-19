package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 时间线纯投影（任务 openclaw-android-render-research P1）。
 * 钉住：未变项复用旧实例（Compose skippable 生效）、变化项保留新实例、
 * 长度变化与空表边界。
 */
class ChatTimelineProjectionTest {

    private fun node(id: Uuid, text: String, msgId: Uuid = Uuid.random()) = MessageNode(
        id = id,
        messages = listOf(
            UIMessage(
                id = msgId,
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Text(text)),
                createdAt = kotlinx.datetime.LocalDateTime(2026, 12, 19, 0, 0, 0),
            ),
        ),
    )

    @Test
    fun `未变项复用旧实例`() {
        val id = Uuid.random()
        val old = listOf(node(id, "你好"), node(Uuid.random(), "旧答"))
        val sameFirst = old[0].copy() // 内容相同的新实例
        val newTail = node(Uuid.random(), "新答")
        val out = projectMessageNodes(old, listOf(sameFirst, newTail))
        assertSame("内容未变 → 复用旧实例（引用相等）", old[0], out[0])
        assertSame(newTail, out[1])
    }

    @Test
    fun `内容变化保留新实例`() {
        val id = Uuid.random()
        val old = listOf(node(id, "流式中…"))
        val updated = node(id, "流式完成，最终回答")
        val out = projectMessageNodes(old, listOf(updated))
        // MessageNode.equals 含 UIMessage（随机 id/createdAt）→ 恒不等，保留新实例
        assertSame(updated, out[0])
        assertEquals("流式完成，最终回答", (out[0].messages[0].parts[0] as UIMessagePart.Text).text)
    }

    @Test
    fun `同引用直接返回`() {
        val list = listOf(node(Uuid.random(), "x"))
        assertSame(list, projectMessageNodes(list, list))
    }

    @Test
    fun `全量同步替换下前缀节点实例稳定`() {
        // 模拟：同步 32 条 user（3.1.12 稳定 id）+ 末尾在流式更新
        val ids = List(33) { Uuid.random() }
        // UIMessage id 也固定（真实链路：3.1.12 withStableId 派生稳定 id）
        val msgIds = List(33) { Uuid.random() }
        val old = ids.mapIndexed { i, id -> node(id, "m$id", msgIds[i]) }
        // 新列表：前 32 项内容相同（重新构造的实例，成员稳定 id 一致），末项文本变化
        val new = ids.mapIndexed { i, id ->
            if (i == 32) node(id, "changed", msgIds[i]) else node(id, "m$id", msgIds[i])
        }
        val out = projectMessageNodes(old, new)
        repeat(32) { i -> assertSame(old[i], out[i]) }
        assertNotSame(old[32], out[32])
    }

    @Test
    fun `空表与增长边界`() {
        assertEquals(0, projectMessageNodes(emptyList(), emptyList()).size)
        val grown = listOf(node(Uuid.random(), "a"), node(Uuid.random(), "b"))
        assertEquals(2, projectMessageNodes(emptyList(), grown).size)
        assertEquals(0, projectMessageNodes(grown, emptyList()).size)
    }
}
