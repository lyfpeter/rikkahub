package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * node 级聚合的回归矩阵（2026-12-13 历史回拉刷屏修复）。
 *
 * 钉住事故：服务端快照把 runner 逐迭代 flush 的每个 tool 行各自成 assistant
 * UIMessage，客户端逐条转候选 → 一轮 3 迭代回拉成 4-5 条独立气泡（bash 卡、
 * send_file 卡×3、最终回复），中间过程在 Rikka 聊天流里全部裸露。
 */
class LyfclawNodeAggregateTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun node(vararg messages: String): JsonObject =
        json.parseToJsonElement("""{"messages":[${messages.joinToString(",")}]}""").jsonObject

    private fun msg(role: String, partsJson: String, createdAt: String = "1797166380.0"): String =
        """{"role":"$role","parts":$partsJson,"createdAt":"$createdAt"}"""

    private val textPart = { t: String ->
        """{"type":"text","text":"${t.replace(
            "\"",
            "\\\""
        ).replace("\n", "\\n")}"}"""
    }
    private fun toolJson(
        name: String
    ) = """{"type":"tool","toolCallId":"call_$name","toolName":"$name","input":"{}","output":[]}"""
    private fun videoJson(name: String) = """{"type":"video","url":"http://x/$name.mp4"}"""

    // 聚合器依赖的三个注入（与 ChatService 生产实现同形）
    private fun mapPart(part: JsonObject): UIMessagePart? = when (part["type"]?.jsonPrimitive?.contentOrNull) {
        "text" -> UIMessagePart.Text(part["text"]?.jsonPrimitive?.contentOrNull ?: "")
        "video" -> UIMessagePart.Video(url = part["url"]?.jsonPrimitive?.contentOrNull ?: "")
        "tool" -> UIMessagePart.Tool(
            toolCallId = part["toolCallId"]?.jsonPrimitive?.contentOrNull ?: "",
            toolName = part["toolName"]?.jsonPrimitive?.contentOrNull ?: "",
            input = part["input"]?.jsonPrimitive?.contentOrNull ?: "",
        )
        else -> null
    }

    private fun parseEpoch(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()

    private fun isMeaningful(parts: List<UIMessagePart>): Boolean =
        parts.any { it !is UIMessagePart.Text || it.text.isNotBlank() }

    private fun candidates(node: JsonObject?) = LyfclawNodeAggregate.candidates(
        node,
        mapPart = ::mapPart,
        parseEpoch = ::parseEpoch,
        isMeaningful = ::isMeaningful,
    )

    // ── 钉住事故形状：22:13 视频轮回拉 ────────────────────────────

    @Test
    fun `video turn collapses to one assistant bubble`() {
        val node = node(
            msg("user", """[${textPart("给16个月宝宝做游戏的视频")}]"""),
            // 空 assistant + bash 工具卡（DB 扁平行形状）
            msg("assistant", """[${toolJson("bash")}]"""),
            // 空 assistant + send_file 工具卡
            msg("assistant", """[${toolJson("tool_call")}]"""),
            // 最终回复：3 视频 + 正文
            msg("assistant", """[${videoJson("a")}, ${videoJson("b")}, ${textPart("视频重新发给你啦 ✅")}]"""),
        )
        val out = candidates(node)
        assertEquals("user 直出 + 聚合单条 assistant", 2, out.size)
        assertEquals(MessageRole.USER, out[0].message.role)
        val assistant = out[1].message
        assertEquals(MessageRole.ASSISTANT, assistant.role)
        assertEquals(
            "tool → media → text 的实时同形",
            listOf("tool", "tool", "video", "video", "text"),
            assistant.parts.map { it::class.simpleName!!.lowercase() },
        )
    }

    @Test
    fun `mid-iteration accumulated texts are collapsed to the final`() {
        val node = node(
            msg("user", """[${textPart("写个长文")}]"""),
            msg("assistant", """[${textPart("第一段开头部分内容比较长啊")}]"""),
            msg("assistant", """[${textPart("第一段开头部分内容比较长啊，加上后续补充的更多内容")}]"""),
        )
        val out = candidates(node)
        assertEquals(2, out.size)
        val texts = out[1].message.parts.filterIsInstance<UIMessagePart.Text>()
        assertEquals("只留最长终稿", 1, texts.size)
        assertTrue(texts[0].text.contains("更多内容"))
    }

    @Test
    fun `task session node without user still yields assistant`() {
        // 定时任务会话：整段无 user 行，DB 里 tool 行被服务端并进 assistant part
        val node = node(
            msg("assistant", """[${toolJson("web_search")}]"""),
            msg("assistant", """[${textPart("🌤️ 北京天气播报（12月13日）")}]"""),
        )
        val out = candidates(node)
        assertEquals(1, out.size)
        assertEquals(MessageRole.ASSISTANT, out[0].message.role)
        assertEquals(2, out[0].message.parts.size)
    }

    @Test
    fun `realtime single assistant node passes through identical shape`() {
        val parts = """[${toolJson("bash")}, ${videoJson("v")}, ${textPart("正文")}]"""
        val node = node(
            msg("user", """[${textPart("问题")}]"""),
            msg("assistant", parts),
        )
        val out = candidates(node)
        assertEquals(2, out.size)
        val assistant = out[1].message.parts
        assertEquals(3, assistant.size)
        assertTrue(assistant[0] is UIMessagePart.Tool)
        assertTrue(assistant[1] is UIMessagePart.Video)
        assertTrue(assistant[2] is UIMessagePart.Text)
    }

    @Test
    fun `epoch takes node max not middle row`() {
        val node = node(
            msg("user", """[${textPart("q")}]""", "1797166380.0"),
            msg("assistant", """[${toolJson("bash")}]""", "1797166381.0"),
            msg("assistant", """[${textPart("终稿")}]""", "1797166389.5"),
        )
        val out = candidates(node)
        assertEquals(1797166389.5, out.last().epoch, 0.001)
    }

    @Test
    fun `empty assistant placeholders alone produce nothing`() {
        val node = node(
            msg("assistant", """[${textPart("")}]"""),
        )
        assertTrue(candidates(node).isEmpty())
    }

    @Test
    fun `unrelated texts are both kept`() {
        val node = node(
            msg("user", """[${textPart("q")}]"""),
            msg("assistant", """[${textPart("回复甲内容互不包含其一")}]"""),
            msg("assistant", """[${textPart("回复乙内容互不包含其二")}]"""),
        )
        val out = candidates(node)
        val texts = out[1].message.parts.filterIsInstance<UIMessagePart.Text>()
        assertEquals("互不包含时按序拼接，不丢信息", 2, texts.size)
    }

    // ── 2026-12-18：只有答案没有提问 ────────────────────────────

    @Test
    fun `user message with only unmappable image degrades to placeholder`() {
        // 用户只发了一张服务端工作区图片：mapPart 无 URL 可映射返回 null，
        // 原先 isMeaningful=false 把整条 user 丢掉 ⇒ 界面只剩答案没有提问。
        val node = node(
            msg("user", """[{"type":"image","url":"/root/.lyfclaw/workspace/a.png"}]"""),
            msg("assistant", """[${textPart("这是你要的图")}]"""),
        )
        val out = candidates(node)
        assertEquals("提问不能再整条消失", 2, out.size)
        assertEquals(MessageRole.USER, out[0].message.role)
        assertEquals("[图片]", (out[0].message.parts.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `user message with blank text and no attachment is still dropped with log`() {
        val logs = mutableListOf<String>()
        val node = node(msg("user", """[${textPart("   ")}]"""))
        val out = LyfclawNodeAggregate.candidates(
            node,
            mapPart = ::mapPart,
            parseEpoch = ::parseEpoch,
            isMeaningful = ::isMeaningful,
            log = { logs.add(it) },
        )
        assertTrue(out.isEmpty())
        assertEquals("空白消息仍丢弃，但必须留日志", 1, logs.size)
    }

    @Test
    fun `user message without createdAt is dropped with log`() {
        val logs = mutableListOf<String>()
        val node = node("""{"role":"user","parts":[${textPart("你好")}]}""")
        val out = LyfclawNodeAggregate.candidates(
            node,
            mapPart = ::mapPart,
            parseEpoch = ::parseEpoch,
            isMeaningful = ::isMeaningful,
            log = { logs.add(it) },
        )
        assertTrue(out.isEmpty())
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("createdAt"))
    }
}
