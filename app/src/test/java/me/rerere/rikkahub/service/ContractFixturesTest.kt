package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * tenant API 响应契约测试（2026-12-15）：与后端共享同一批黄金 fixtures。
 *
 * fixtures 由后端 `composition/tests/test_tenant_contract_fixtures.py` 从**真实
 * TestClient 响应**导出（shared/contracts/fixtures/ 下的 JSON 文件，随父仓提交）——
 * 后端改响应结构 → 后端测试刷新 fixtures → 本测试**立刻红**，模型漂移在
 * 提交前暴露，不再靠运行期静默失败（历史事故：schedule.enabled 是 SQLite
 * INTEGER 而非 JSON boolean，安卓端严格解码 → 列表静默恒空）。
 *
 * 路径说明：mobile 是父仓 submodule，测试按 `../../../shared/contracts/fixtures`
 * 相对回溯；CI 跑 gradle 前须 checkout submodule 同级父仓。
 */
class ContractFixturesTest {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun fixture(name: String): String {
        // app/src/test/... → 仓库根（client/mobile）→ 父仓（lyfclaw）
        val path = File(System.getProperty("user.dir")).let { dir ->
            generateSequence(dir) { it.parentFile }
                .map { it.resolve("shared/contracts/fixtures/$name") }
                .firstOrNull { it.exists() }
        } ?: error(
            "fixture $name 未找到：须在 client/mobile submodule 所在的父仓内运行" +
                "（shared/contracts/fixtures/ 由后端 test_tenant_contract_fixtures.py 导出）",
        )
        return path.readText()
    }

    @Test
    fun `sessions list decodes into LyfclawSessionSummary`() {
        val resp = json.decodeFromString(LyfclawSessionsResponse.serializer(), fixture("tenant_sessions_list.json"))
        assertEquals(1, resp.total)
        val row = resp.sessions.single()
        assertEquals("bot:__direct__1:conv:fixture-conv-1", row.id)
        assertEquals("__direct__1", row.botId)
        assertEquals("fixturebot", row.botLabel)
        assertEquals(4, row.messageCount)
        assertEquals(2, row.turnCount)
        assertTrue(row.updatedAt > 0)
    }

    @Test
    fun `bots list decodes label display name and runtime`() {
        val resp = json.decodeFromString(LyfclawBotsResponse.serializer(), fixture("tenant_bots_list.json"))
        val bot = resp.bots.single()
        assertEquals("fixturebot", bot.label)
        assertEquals("fixturebot", bot.displayName)
        assertEquals("auto", bot.runtime)
    }

    @Test
    fun `schedule enabled accepts sqlite integer shape`() {
        // 历史事故回归：enabled 后端是 INTEGER 0/1，不是 JSON boolean——严格按
        // Boolean 解码曾让列表静默恒空（runCatching 把整行丢掉）。
        val tasks = parseTasks(fixture("tenant_schedule_list.json"))
        assertEquals(2, tasks.size)
        assertTrue(tasks.first { it.id == "task_fixture_1" }.enabled)
        assertFalse(tasks.first { it.id == "task_fixture_0" }.enabled)
    }

    @Test
    fun `schedule runs decode status and timestamps`() {
        val text = fixture("tenant_schedule_runs.json")
        val arr = json.parseToJsonElement(text).jsonObject["runs"] as JsonArray
        val runs = arr.mapNotNull {
            runCatching {
                json.decodeFromString(LyfclawChatService.LyfclawScheduleRun.serializer(), it.toString())
            }.getOrNull()
        }
        val run = runs.single()
        assertEquals("run_fixture_1", run.runId)
        assertEquals("task_fixture_1", run.taskId)
        assertEquals("ok", run.status)
        assertEquals(1_764_000_100.0, run.startedAt, 0.01)
    }

    @Test
    fun `session branches decode active flag`() {
        val resp = json.decodeFromString(
            LyfclawBranchesResponse.serializer(),
            fixture("tenant_session_branches.json"),
        )
        assertEquals(2, resp.branches.size)
        val main = resp.branches.first { it.branchId == "main" }
        assertTrue(main.active)
        assertFalse(resp.branches.first { it.branchId == "b2" }.active)
    }

    @Test
    fun `runtimes list decodes id and label`() {
        val resp = json.decodeFromString(
            LyfclawRuntimesResponse.serializer(),
            fixture("tenant_bots_runtimes.json"),
        )
        val rt = resp.runtimes.single()
        assertEquals("auto", rt.id)
        assertTrue(rt.label.isNotBlank())
    }

    /** 与 LyfclawChatService.parseArrayField 同构的解码（列表行级容错）。 */
    private fun parseTasks(text: String): List<LyfclawChatService.LyfclawScheduleTask> {
        val arr = json.parseToJsonElement(text).jsonObject["tasks"] as JsonArray
        return arr.mapNotNull {
            runCatching {
                json.decodeFromString(LyfclawChatService.LyfclawScheduleTask.serializer(), it.toString())
            }.getOrNull()
        }
    }
}
