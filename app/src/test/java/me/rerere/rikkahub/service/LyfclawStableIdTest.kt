package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 稳定 UI key（任务 openclaw-android-render-research P1）。
 * 钉住：同身份跨次同步派生同 id（LazyColumn key 不跳变）；不同身份 id 不同；
 * 无身份不动原 id。
 */
class LyfclawStableIdTest {

    private fun candidate(ident: LyfclawMessageIdentity?): LyfclawCandidate =
        LyfclawCandidate(
            epoch = 1000.0,
            message = UIMessage(
                id = Uuid.random(),
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Text("在吗")),
            ),
            identity = ident,
        )

    @Test
    fun `快照行身份跨实例派生相同 id`() {
        val a = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:574", setOf(574L)))
        val b = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:574", setOf(574L)))
        assertEquals("随机初始 id 不同，但派生后相同", a.withStableId().message.id, b.withStableId().message.id)
    }

    @Test
    fun `不同行身份派生不同 id`() {
        val a = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:1", setOf(1L))).withStableId()
        val b = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:2", setOf(2L))).withStableId()
        assertNotEquals(a.message.id, b.message.id)
    }

    @Test
    fun `node 身份快照域与实时域派生不同 id`() {
        val aggr = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.NODE_AGG, "node:conv-a:0", setOf(5L)))
        val rt = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.REALTIME_NODE, "node:conv-a:0"))
        assertNotEquals(aggr.withStableId().message.id, rt.withStableId().message.id)
    }

    @Test
    fun `无身份不动原 id`() {
        val raw = candidate(null)
        assertEquals(raw.message.id, raw.withStableId().message.id)
    }

    @Test
    fun `派生 id 是合法确定性 UUID`() {
        val id = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:574", setOf(574L)))
            .withStableId().message.id
        // 两次独立构造（不同初始随机 id）结果一致 → 确定性
        val again = candidate(LyfclawMessageIdentity(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, "row:574", setOf(574L)))
            .withStableId().message.id
        assertEquals(id, again)
    }
}
