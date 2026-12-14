package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.service.LyfclawChatService.LyfclawScheduleTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 定时任务行解码（`GET /api/tenant/schedule/list`）。
 *
 * 钉住事故：服务端 `enabled` 是 SQLite INTEGER（0/1），不是 JSON boolean。按 `Boolean`
 * 严格解码会抛异常，而 `listScheduleTasks` 的 `runCatching.getOrNull()` 把整行静默丢掉，
 * 于是安卓端列表恒空（web 端 JS 把 1 当真值，故只有安卓复现）。
 */
class LyfclawScheduleTaskDecodeTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun decode(body: String): LyfclawScheduleTask =
        json.decodeFromString(LyfclawScheduleTask.serializer(), body)

    @Test
    fun `decodes server row with integer enabled`() {
        val task = decode(
            """
            {"id":"task_1796891128_2391481c","name":"发送消息：你好","expr":"*/5 * * * *",
             "message":"发送消息：你好","bot_label":"ub_59359c2753bdc3a9","enabled":1,
             "next_run":1796897700.0,"run_at":"","task_type":"cron",
             "tenant_id":"default","owner_principal_id":"tenant-admin:admin1"}
            """.trimIndent()
        )

        assertEquals("task_1796891128_2391481c", task.id)
        assertEquals("*/5 * * * *", task.expr)
        assertEquals("ub_59359c2753bdc3a9", task.botLabel)
        assertTrue(task.enabled)
        assertEquals(1796897700.0, task.nextRun, 0.0)
    }

    @Test
    fun `integer zero enabled is disabled`() {
        assertFalse(decode("""{"id":"t1","enabled":0}""").enabled)
    }

    @Test
    fun `boolean enabled still accepted`() {
        assertTrue(decode("""{"id":"t1","enabled":true}""").enabled)
        assertFalse(decode("""{"id":"t1","enabled":false}""").enabled)
    }

    @Test
    fun `missing enabled defaults to enabled`() {
        assertTrue(decode("""{"id":"t1"}""").enabled)
    }

    @Test
    fun `quoted numeric enabled is tolerated`() {
        assertTrue(decode("""{"id":"t1","enabled":"1"}""").enabled)
        assertFalse(decode("""{"id":"t1","enabled":"0"}""").enabled)
    }
}
