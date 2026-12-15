package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 定时任务行解码（`GET /api/tenant/schedule/list`，**生成 model**）。
 *
 * 钉住事故：服务端 `enabled` 是 SQLite INTEGER（0/1），不是 JSON boolean。
 * 手写时代曾按 `Boolean` 严格解码抛异常，`runCatching.getOrNull()` 把整行静默
 * 丢弃 → 安卓列表恒空（web 端 JS 把 1 当真值，故只有安卓复现）。
 *
 * 2026-12-15 切换 openapi-generator 生成 model 后，`enabled` 在后端契约
 * （contract_models.ScheduleTaskRow）显式固化为 `Int`——类型即文档，bool
 * 容错不再需要（后端若发 bool 会直接解码失败暴露，而非静默丢行）。
 * 真值判定统一 `(enabled ?: 1) != 0`（调用方 SchedulePage 同口径）。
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
        assertEquals(1, task.enabled)
        assertEquals(true, ((task.enabled ?: 1) != 0))
        assertEquals(1796897700.0, task.nextRun!!, 0.0)
    }

    @Test
    fun `integer zero enabled is disabled`() {
        val task = decode("""{"id":"t1","enabled":0}""")
        assertEquals(0, task.enabled)
        assertEquals(false, ((task.enabled ?: 1) != 0))
    }

    @Test
    fun `missing enabled decodes to null and defaults enabled by convention`() {
        // 缺字段 → null（生成 model 无默认值）；调用方 `(enabled ?: 1) != 0` 按启用处理
        val task = decode("""{"id":"t1"}""")
        assertNull(task.enabled)
        assertEquals(true, ((task.enabled ?: 1) != 0))
    }
}
