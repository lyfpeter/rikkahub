package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.service.LyfclawChatService.LyfclawSseEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 修订号跳号判定：跳号（≥2）/回退 ⇒ 全量回拉信号；rev=0（旧服务端）不参与。
 */
class RevGapDetectionTest {
    private fun snapshotJson(rev: Long, id: String = "dm-x") = buildJsonObject {
        put("type", "snapshot")
        put("rev", rev)
        put("conversation", buildJsonObject { put("id", id) })
    }

    @Test
    fun `rev parsed from payload and zero when absent`() {
        assertEquals(7L, LyfclawSseEvent.Snapshot(snapshotJson(7)).revIfPresent())
        assertEquals("dm-x", LyfclawSseEvent.Snapshot(snapshotJson(1)).sessionIdIfPresent())
        // 没有 rev 字段（旧服务端）→ 0；session id 仍可读
        val noRev = Json.parseToJsonElement("""{"type":"snapshot","conversation":{"id":"dm-y"}}""")
        assertEquals(0L, LyfclawSseEvent.Snapshot(noRev as kotlinx.serialization.json.JsonObject).revIfPresent())
        assertEquals("dm-y", LyfclawSseEvent.Snapshot(noRev).sessionIdIfPresent())
        // payload 为 null（容错）
        assertEquals(0L, LyfclawSseEvent.Snapshot(null).revIfPresent())
        assertEquals(null, LyfclawSseEvent.Snapshot(null).sessionIdIfPresent())
    }

    @Test
    fun `consecutive revs do not jump`() {
        var last = 0L
        for (rev in 1L..3L) {
            val (updated, jumped) = detectRevGap(last, rev)
            assertFalse(jumped)
            last = updated
        }
        assertEquals(3L, last)
    }

    @Test
    fun `gap of two or more jumps`() {
        val (last, _) = detectRevGap(0L, 2L)
        val (updated, jumped) = detectRevGap(last, 5L) // 2 → 5：中间丢 2 帧
        assertTrue(jumped)
        assertEquals(5L, updated)
    }

    @Test
    fun `rev going backwards jumps`() {
        val (last, _) = detectRevGap(0L, 10L)
        val (_, jumped) = detectRevGap(last, 4L) // 服务端换库/重置
        assertTrue(jumped)
    }

    @Test
    fun `rev zero never participates`() {
        // 0 不更新 lastSeen：后续正常 rev 不因中间出现过 0 而误报
        val (last1, j1) = detectRevGap(0L, 0L)
        assertFalse(j1)
        assertEquals(0L, last1)
        val (last2, j2) = detectRevGap(last1, 3L)
        assertFalse(j2)
        val (last3, j3) = detectRevGap(last2, 0L)
        assertFalse(j3)
        assertEquals(3L, last3)
        // 已有 lastSeen=3 后再来 1（回退但<2）也应跳——服务端没道理倒退
        val (_, j4) = detectRevGap(last3, 1L)
        assertTrue(j4)
    }
}
