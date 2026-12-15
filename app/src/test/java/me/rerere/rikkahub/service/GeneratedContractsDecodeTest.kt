package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.lyfclawcontracts.models.DevicesListResponse
import me.rerere.rikkahub.data.lyfclawcontracts.models.DirectBotsResponse
import me.rerere.rikkahub.data.lyfclawcontracts.models.ScheduleListResponse
import me.rerere.rikkahub.data.lyfclawcontracts.models.ScheduleRunsResponse
import me.rerere.rikkahub.data.lyfclawcontracts.models.SessionBranchesResponse
import me.rerere.rikkahub.data.lyfclawcontracts.models.SessionsListResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **生成 model**（openapi-generator 产物）解码 fixtures 验证（2026-12-15，codegen 接入）。
 *
 * `me.rerere.rikkahub.data.lyfclawcontracts.models` 由 `:app:openApiGenerate` 从
 * 后端 `tenant-responses-3.0.openapi.json` 编译期生成（产物在 build/generated，
 * 不进版本库）。本测试用同一批 fixtures 黄金文件解码，证明 codegen 产物与
 * 手写 model 功能等价——后续把手写 model 逐点替换为生成 model 时，此测试即
 * 替换模板（每换一个端点把 [ContractFixturesTest] 对应用例迁过来）。
 */
class GeneratedContractsDecodeTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun fixture(name: String): String {
        val path = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { it.resolve("shared/contracts/fixtures/$name") }
            .firstOrNull { it.exists() }
            ?: error("fixture $name 未找到（须在父仓内运行）")
        return path.readText()
    }

    @Test
    fun `generated sessions model decodes fixture`() {
        val resp = json.decodeFromString(SessionsListResponse.serializer(), fixture("tenant_sessions_list.json"))
        assertEquals(1, resp.total)
        val row = resp.sessions.orNotNull().single()
        assertEquals("bot:__direct__1:conv:fixture-conv-1", row.id)
        assertEquals("__direct__1", row.botId)
        assertEquals(4, row.messageCount)
        assertEquals(2, row.turnCount)
        assertTrue((row.updatedAt ?: 0.0) > 0)
    }

    @Test
    fun `generated bots model decodes fixture`() {
        val resp = json.decodeFromString(DirectBotsResponse.serializer(), fixture("tenant_bots_list.json"))
        val bot = resp.bots.orNotNull().single()
        assertEquals("fixturebot", bot.label)
        assertEquals("fixturebot", bot.displayName)
        assertEquals("auto", bot.runtime)
        assertEquals("A-1", bot.model)
        assertTrue(bot.models.orNotNull().contains("A-1"))
    }

    @Test
    fun `generated schedule model decodes sqlite integer enabled`() {
        val resp = json.decodeFromString(ScheduleListResponse.serializer(), fixture("tenant_schedule_list.json"))
        val tasks = resp.tasks.orNotNull()
        assertEquals(2, tasks.size)
        // enabled 契约 = int（SQLite 0/1 事故锚点）：生成的字段类型 Int 而非 Boolean
        assertEquals(1, tasks.first { it.id == "task_fixture_1" }.enabled)
        assertEquals(0, tasks.first { it.id == "task_fixture_0" }.enabled)
    }

    @Test
    fun `generated runs model decodes fixture`() {
        val resp = json.decodeFromString(ScheduleRunsResponse.serializer(), fixture("tenant_schedule_runs.json"))
        val run = resp.runs.orNotNull().single()
        assertEquals("run_fixture_1", run.runId)
        assertEquals("ok", run.status)
        assertEquals(1_764_000_100.0, run.startedAt!!, 0.01)
    }

    @Test
    fun `generated branches model decodes active flag`() {
        val resp = json.decodeFromString(
            SessionBranchesResponse.serializer(),
            fixture("tenant_session_branches.json"),
        )
        val main = resp.branches.orNotNull().first { it.branchId == "main" }
        assertTrue(main.active == true)
        assertFalse(resp.branches.orNotNull().first { it.branchId == "b2" }.active == true)
    }

    @Test
    fun `generated devices model decodes two sessions`() {
        val resp = json.decodeFromString(DevicesListResponse.serializer(), fixture("tenant_devices_list.json"))
        val devices = resp.devices.orNotNull()
        assertEquals(2, devices.size)
        assertTrue(devices.any { it.clientType == "android" && it.deviceId == "device-fixture" })
    }

    private fun <T> T?.orNotNull(): T = requireNotNull(this) { "生成的响应列表字段不应为 null" }
}
