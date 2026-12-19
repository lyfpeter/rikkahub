package me.rerere.rikkahub.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 持久身份解析（任务 rikka-identity-dedup S1）。
 * 钉住：id 形状漂移 → null 走内容签名回退，不抛异常；B 域消息 id 不当身份。
 */
class LyfclawMessageIdentityTest {

    @Test
    fun `快照行 id 解析为 SNAPSHOT_ROW`() {
        val id = LyfclawMessageIdParser.fromMessageId("msg_574")
        assertNotNull(id)
        assertEquals(LyfclawMessageIdentity.Kind.SNAPSHOT_ROW, id!!.kind)
        assertEquals(574L, id.memberRowIds.single())
    }

    @Test
    fun `实时帧消息 id 不当身份`() {
        assertNull(LyfclawMessageIdParser.fromMessageId("msg_user_0"))
        assertNull(LyfclawMessageIdParser.fromMessageId("msg_assistant_3"))
    }

    @Test
    fun `畸形 id 与空值返回 null`() {
        assertNull(LyfclawMessageIdParser.fromMessageId(null))
        assertNull(LyfclawMessageIdParser.fromMessageId(""))
        assertNull(LyfclawMessageIdParser.fromMessageId("msg_"))
        assertNull(LyfclawMessageIdParser.fromMessageId("msg_abc"))
        assertNull(LyfclawMessageIdParser.fromMessageId("574"))
        assertNull(LyfclawMessageIdParser.fromMessageId("node_x_0"))
    }

    @Test
    fun `node id 按来源分域`() {
        val rt = LyfclawMessageIdParser.fromNodeId("node_bot:1:conv:abc_0", NodeSource.REALTIME)
        assertEquals(LyfclawMessageIdentity.Kind.REALTIME_NODE, rt!!.kind)
        val snap = LyfclawMessageIdParser.fromNodeId("node_bot:1:conv:abc_0", NodeSource.SNAPSHOT)
        assertEquals(LyfclawMessageIdentity.Kind.NODE_AGG, snap!!.kind)
    }

    @Test
    fun `跨域不可比`() {
        val rt = LyfclawMessageIdParser.fromNodeId("node_x_0", NodeSource.REALTIME)
        val snap = LyfclawMessageIdParser.fromNodeId("node_x_0", NodeSource.SNAPSHOT)
        assertFalse(rt!!.sameAs(snap))
        assertTrue(rt.sameAs(LyfclawMessageIdParser.fromNodeId("node_x_0", NodeSource.REALTIME)))
    }

    @Test
    fun `node id 畸形返回 null`() {
        assertNull(LyfclawMessageIdParser.fromNodeId(null, NodeSource.SNAPSHOT))
        assertNull(LyfclawMessageIdParser.fromNodeId("node_", NodeSource.SNAPSHOT))
        assertNull(LyfclawMessageIdParser.fromNodeId("node_abc", NodeSource.SNAPSHOT))
    }
}
