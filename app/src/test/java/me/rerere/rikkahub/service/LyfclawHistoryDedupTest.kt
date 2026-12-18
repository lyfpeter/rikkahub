package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 全量历史回拉的跨会话去重 + 稳定排序（2026-12-18 重装后历史混乱修复）。
 *
 * 钉住事故：同一 bot 多个服务端会话拍平进一个窗口，同一条消息在多个会话里
 * 都有副本时原样重复；同秒消息顺序随并发拉取完成先后变化，每次回拉都重排。
 */
class LyfclawHistoryDedupTest {

    private fun msg(role: MessageRole, text: String) = UIMessage(
        id = Uuid.random(),
        role = role,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun textOf(m: UIMessage): String =
        m.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

    private fun run(items: List<SessionMessage>) =
        LyfclawHistoryDedup.dedupAndSort(items, ::textOf) { "" }

    @Test
    fun `跨会话相同消息只保留一条`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "同一个问题")),
            SessionMessage("bot:1:conv:b", 0, 1001.0, msg(MessageRole.USER, "同一个问题")),
        )
        val out = run(items)
        assertEquals(1, out.size)
        assertEquals("bot:1:conv:a", out.single().sessionId)
    }

    @Test
    fun `同会话内的重复发言是真实内容予以保留`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "好的")),
            SessionMessage("bot:1:conv:a", 1, 1005.0, msg(MessageRole.USER, "好的")),
        )
        assertEquals(2, run(items).size)
    }

    @Test
    fun `同秒消息按会话键与原序号稳定排序`() {
        val items = listOf(
            SessionMessage("bot:1:conv:b", 1, 1000.0, msg(MessageRole.ASSISTANT, "b1")),
            SessionMessage("bot:1:conv:a", 1, 1000.0, msg(MessageRole.ASSISTANT, "a1")),
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "a0")),
        )
        assertEquals(listOf("a0", "a1", "b1"), run(items).map { textOf(it.message) })
    }

    @Test
    fun `空文本且无工具无媒体的消息不参与去重`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.ASSISTANT, "   ")),
            SessionMessage("bot:1:conv:b", 0, 1001.0, msg(MessageRole.ASSISTANT, "   ")),
        )
        assertEquals(2, run(items).size)
    }

    @Test
    fun `不同内容的消息不受影响`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "问题甲")),
            SessionMessage("bot:1:conv:b", 0, 1001.0, msg(MessageRole.USER, "问题乙")),
        )
        assertEquals(2, run(items).size)
    }
}
