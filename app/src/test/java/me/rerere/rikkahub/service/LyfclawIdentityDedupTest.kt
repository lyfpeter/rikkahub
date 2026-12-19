package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 身份去重回归矩阵（任务 rikka-identity-dedup，R4）。
 *
 * 对齐主仓修复纪律的「同类 payload 矩阵」：每类形状断言「不误删 + 不重复」。
 * 根因锚：12-18 尾段判重 / 12-19 跨会话去重两次「误删 user 提问」事故——
 * 内容签名在「连问两遍」「跨会话副本」场景必然误删（"Equal text is not
 * message identity"，openclaw）。
 */
class LyfclawIdentityDedupTest {

    private fun msg(role: MessageRole, text: String) = UIMessage(
        id = Uuid.random(),
        role = role,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun rowId(n: Long) = LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:$n", setOf(n))

    private fun textOf(m: UIMessage): String =
        m.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

    private fun run(items: List<SessionMessage>, log: (String) -> Unit = {}) =
        LyfclawHistoryDedup.dedupAndSort(items, ::textOf, { "" }, log)

    /** M2：同会话连问两遍「在吗」——身份不同，两条都必须保留。 */
    @Test
    fun `M2 同会话连问两遍不再被内容签名吞掉`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "在吗"), rowId(1)),
            SessionMessage("bot:1:conv:a", 1, 1005.0, msg(MessageRole.USER, "在吗"), rowId(2)),
            SessionMessage("bot:1:conv:a", 2, 1006.0, msg(MessageRole.ASSISTANT, "在的")),
        )
        val out = run(items)
        assertEquals(2, out.count { it.message.role == MessageRole.USER && textOf(it.message) == "在吗" })
    }

    /** M1：同一 DB 行出现在两个会话（fork 副本）——同身份副本按活跃度归属，让位方 park。 */
    @Test
    fun `M1 快照双副本同身份让位且有 park 记账`() {
        val old = "bot:1:conv:grp-x"
        val new = "bot:1:conv:grp-x#1796821507"
        val parks = mutableListOf<String>()
        val items = listOf(
            // 旧会话（最新 epoch=1001）：与旧算法事故同形状
            SessionMessage(old, 0, 1000.0, msg(MessageRole.USER, "在吗"), rowId(411)),
            SessionMessage(old, 1, 1001.0, msg(MessageRole.ASSISTANT, "在的"), rowId(412)),
            // 新会话（最新 epoch=2000）：同 DB 行 id 的副本 + 专属新行
            SessionMessage(new, 0, 1500.0, msg(MessageRole.USER, "在吗"), rowId(411)),
            SessionMessage(new, 1, 1501.0, msg(MessageRole.ASSISTANT, "在的"), rowId(412)),
            SessionMessage(new, 2, 2000.0, msg(MessageRole.USER, "今天北京天气"), rowId(430)),
        )
        val out = run(items) { parks.add(it) }
        // 「在吗」两份（同 row 411）：归属新会话，旧副本让位（park）
        assertEquals(listOf(new), out.filter { textOf(it.message) == "在吗" }.map { it.sessionId })
        assertTrue(parks.isNotEmpty())
        // 新会话专属提问保留
        assertEquals(1, out.count { textOf(it.message) == "今天北京天气" })
    }

    /** M6 复合：不同会话各有一条「在吗」（不同行 id）——各自保留，互不吞。 */
    @Test
    fun `M6 不同会话的同名提问各自保留`() {
        val a = "bot:1:conv:a"
        val b = "bot:1:conv:b"
        val items = listOf(
            SessionMessage(a, 0, 1000.0, msg(MessageRole.USER, "在吗"), rowId(1)),
            SessionMessage(b, 0, 1500.0, msg(MessageRole.USER, "在吗"), rowId(2)),
        )
        val out = run(items)
        assertEquals(2, out.size)
        assertEquals(setOf(a, b), out.map { it.sessionId }.toSet())
    }

    /** M5：无身份脏数据（历史库 / 旧版形状）→ 退化为内容签名裁决，不给 M2 让路。 */
    @Test
    fun `M5 无身份时退化为内容签名不再误删同会话连问`() {
        val items = listOf(
            SessionMessage("bot:1:conv:a", 0, 1000.0, msg(MessageRole.USER, "在吗")),
            SessionMessage("bot:1:conv:a", 1, 1005.0, msg(MessageRole.USER, "在吗")),
        )
        // 无身份回退 = 现状行为：同会话重复按真实发言保留（旧语义）
        val out = run(items)
        assertEquals(2, out.size)
    }

    /** M3：同一 node_update 多帧重放（同 NODE 身份）→ doMerge 批内只留一条（doMerge 侧单测见 ChatService 现有；此处锁聚合器身份穿透）。 */
    @Test
    fun `M3 聚合器给快照 user 行带上 SNAPSHOT_ROW 身份`() {
        val nodeJson = """{"id":"node_bot:1:conv:a_0","messages":[
            {"id":"msg_574","role":"user","parts":[{"type":"text","text":"在吗"}],"createdAt":"1795615271.6"},
            {"id":"msg_575","role":"assistant","parts":[{"type":"text","text":"在的"}],"createdAt":"1795615273.2"}
        ]}"""
        val node = me.rerere.rikkahub.utils.JsonInstant.parseToJsonElement(nodeJson).let { it as kotlinx.serialization.json.JsonObject }
        val out = LyfclawNodeAggregate.candidates(
            node,
            mapPart = { el ->
                (el as? kotlinx.serialization.json.JsonObject)
                    ?.get("text")?.let { t -> UIMessagePart.Text(t.toString().trim('"')) }
            },
            parseEpoch = { it?.toDoubleOrNull() },
            isMeaningful = { true },
            nodeSource = NodeSource.SNAPSHOT,
        )
        val user = out.first { it.message.role == MessageRole.USER }
        assertEquals(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, user.identity?.kind)
        assertEquals(setOf(574L), user.identity?.memberRowIds)
        val asst = out.first { it.message.role == MessageRole.ASSISTANT }
        assertEquals(LyfclawMessageIdentity.Kind.NODE_AGG, asst.identity?.kind)
        assertEquals(setOf(575L), asst.identity?.memberRowIds)
    }

    /** M4：实时帧（B 域）身份 ≠ 快照（A 域）身份——跨域不可比，留给对账整段替换吸收。 */
    @Test
    fun `M4 实时帧与快照身份跨域不可比`() {
        val rt = LyfclawMessageIdParser.fromNodeId("node_bot:1:conv:a_0", NodeSource.REALTIME)
        val snap = LyfclawMessageIdParser.fromNodeId("node_bot:1:conv:a_0", NodeSource.SNAPSHOT)
        assertTrue(rt != null && snap != null && !rt.sameAs(snap))
    }
}
