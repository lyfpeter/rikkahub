package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快照补尾 / 尾段去重 / 增量合并的**统一文本口径**。
 *
 * 钉住事故（2026-12-10）：出站回复带 `⏱ HH:MM | 耗时` 前置而落库文本不带，
 * 精确比对恒不相等 ⇒ 每次 sync 都追加本地尾段；空文本纯工具卡无条件保留 ⇒ 逐轮累积。
 */
class LyfclawMergeTextTest {

    private fun text(msg: String) = UIMessagePart.Text(msg)

    private fun assistant(vararg parts: UIMessagePart) =
        UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList())

    private fun tool(id: String) =
        UIMessagePart.Tool(toolCallId = id, toolName = "bash", input = "{}")

    private fun reasoning(text: String) = UIMessagePart.Reasoning(text)

    private fun video(url: String) = UIMessagePart.Video(url)

    // ── 时间前置剥离 ────────────────────────────────────────────────

    @Test
    fun `outbound time header and stored body normalize to the same text`() {
        val body = "定时任务已删除。该任务此前每个计划时间都会失败，现已停止触发。"
        val outbound = "⏱ 18:22 | 4秒\n\n$body"
        // 事故实测：reply_len=81 / text_len=95，差 14 = 前置 12 字 + 2 换行
        assertEquals(14, outbound.length - body.length)
        assertEquals(
            LyfclawMergeText.normalize(body),
            LyfclawMergeText.normalize(outbound),
        )
        assertTrue(
            LyfclawMergeText.isSame(
                LyfclawMergeText.normalize(outbound),
                LyfclawMergeText.normalize(body),
            )
        )
    }

    @Test
    fun `all duration forms are stripped`() {
        val body = "巡检正常，无异常项。"
        for (header in listOf("⏱ 09:05 | 4秒", "⏱ 18:22 | 3分20秒", "⏱ 23:59 | 12分钟")) {
            assertEquals(
                "header=$header",
                LyfclawMergeText.normalize(body),
                LyfclawMergeText.normalize("$header\n\n$body"),
            )
        }
    }

    @Test
    fun `variation selector after stopwatch is tolerated`() {
        val body = "已完成。"
        assertEquals(
            LyfclawMergeText.normalize(body),
            LyfclawMergeText.normalize("⏱\uFE0F 18:22 | 4秒\n\n$body"),
        )
    }

    @Test
    fun `whitespace is removed on both sides`() {
        assertEquals(
            LyfclawMergeText.normalize("你好 世界\n\n再见"),
            LyfclawMergeText.normalize("你好世界 再见"),
        )
    }

    @Test
    fun `header-like text inside body is not stripped`() {
        val body = "前言\n⏱ 18:22 | 4秒\n\n后语"
        val normalized = LyfclawMergeText.normalize(body)
        assertTrue("正文中的前置样文本必须保留", normalized.contains("⏱"))
        assertTrue(normalized.contains("前言"))
        assertTrue(normalized.contains("后语"))
    }

    @Test
    fun `body without header is unchanged apart from whitespace`() {
        assertEquals("巡检正常", LyfclawMergeText.normalize("巡检正常"))
        assertEquals("", LyfclawMergeText.normalize(""))
    }

    // ── 同一性判定 ──────────────────────────────────────────────────

    @Test
    fun `equal normalized texts are the same message`() {
        assertTrue(LyfclawMergeText.isSame("abcdefghij", "abcdefghij"))
    }

    @Test
    fun `long texts match by bidirectional containment`() {
        val full = "这是一段足够长的回复正文内容用于测试包含关系"
        val partial = "足够长的回复正文内容用于测试"
        assertTrue(LyfclawMergeText.isSame(full, partial))
        assertTrue(LyfclawMergeText.isSame(partial, full))
    }

    @Test
    fun `short texts do not match by containment`() {
        // 短提醒（「好的」「已完成」）不得因包含关系被误判成同一条
        assertFalse(LyfclawMergeText.isSame("好的收到", "好的"))
        assertFalse(LyfclawMergeText.isSame("已完成", "完成"))
    }

    @Test
    fun `empty text never matches`() {
        assertFalse(LyfclawMergeText.isSame("", ""))
        assertFalse(LyfclawMergeText.isSame("", "任意内容"))
        assertFalse(LyfclawMergeText.isSame("任意内容", ""))
    }

    @Test
    fun `different long texts are not the same`() {
        assertFalse(
            LyfclawMergeText.isSame(
                "第一段完全不同的回复正文内容甲",
                "第二段完全不同的回复正文内容乙",
            )
        )
    }

    // ── 空文本工具卡签名 ────────────────────────────────────────────

    @Test
    fun `tool-only message has stable structural signature`() {
        val a = assistant(tool("call_1"), tool("call_2"))
        val b = assistant(tool("call_1"), tool("call_2"))
        assertEquals("", a.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
        assertEquals(LyfclawMergeText.toolSignature(a), LyfclawMergeText.toolSignature(b))
        assertTrue(LyfclawMergeText.toolSignature(a).isNotEmpty())
    }

    @Test
    fun `different tool ids give different signatures`() {
        assertNotEquals(
            LyfclawMergeText.toolSignature(assistant(tool("call_1"))),
            LyfclawMergeText.toolSignature(assistant(tool("call_2"))),
        )
    }

    @Test
    fun `message without tool parts has empty signature so it is kept`() {
        // 拿不到工具 id 的空消息无法区分，签名必须为空串（调用方据此保留，不误删）
        assertEquals("", LyfclawMergeText.toolSignature(assistant()))
        assertEquals("", LyfclawMergeText.toolSignature(assistant(text(""))))
    }

    @Test
    fun `signature includes role`() {
        val toolPart = tool("call_1")
        val asAssistant = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(toolPart))
        val asTool = UIMessage(role = MessageRole.TOOL, parts = listOf(toolPart))
        assertNotEquals(
            LyfclawMergeText.toolSignature(asAssistant),
            LyfclawMergeText.toolSignature(asTool),
        )
    }

    // ── 尾段判重（2026-12-18 node_update 帧重放） ──────────────────

    @Test
    fun `tool-only frame replayed is duplicate of the same tail`() {
        // node_update 每帧重新生成 createdAt，时间水位挡不住；纯工具帧没有正文/媒体，
        // 旧尾段口径完全判不出来，只能靠 toolCallId 交集。
        val tail = assistant(reasoning("先查一下天气"), tool("call_1"))
        val candidate = assistant(tool("call_1"))
        assertTrue(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `growing tool set frame is still duplicate`() {
        val tail = assistant(tool("call_1"))
        val candidate = assistant(tool("call_1"), tool("call_2"))
        assertTrue("同一节点累计新工具也不得再追加一条", LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `different tool ids are not duplicate`() {
        val tail = assistant(tool("call_1"))
        val candidate = assistant(tool("call_2"))
        assertFalse(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `short text growing under the length threshold is duplicate when tools overlap`() {
        val tail = assistant(tool("call_1"), text("好"))
        val candidate = assistant(tool("call_1"), text("好的，已订好机票"))
        assertTrue(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `reasoning accumulation frame is duplicate`() {
        val tail = assistant(reasoning("我在想今天适合做什么"))
        val candidate = assistant(reasoning("我在想今天适合做什么，先查一下天气"))
        assertTrue(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `different reasoning is not duplicate`() {
        val tail = assistant(reasoning("先查天气再决定"))
        val candidate = assistant(reasoning("换个话题聊点别的"))
        assertFalse(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `media superset frame is duplicate by url overlap`() {
        // 首帧只有 1 个视频，后续帧补齐成 3 个：整串签名不等，但第一个 URL 重叠。
        val tail = assistant(video("http://x/a.mp4"))
        val candidate = assistant(
            video("http://x/a.mp4"),
            video("http://x/b.mp4"),
            video("http://x/c.mp4"),
        )
        assertTrue(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }

    @Test
    fun `different media is not duplicate`() {
        val tail = assistant(video("http://x/a.mp4"))
        val candidate = assistant(video("http://x/b.mp4"))
        assertFalse(LyfclawMergeText.isDuplicateOf(candidate, tail))
    }
}
