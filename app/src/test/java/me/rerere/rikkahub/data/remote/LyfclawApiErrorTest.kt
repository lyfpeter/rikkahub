package me.rerere.rikkahub.data.remote

import me.rerere.common.http.SseConnectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * lyfclaw API 错误类型化（2026-12-14）：
 * 语义判定（认证失败 / 可重试）走结构化 code，不再 `message.contains("401")` 文本匹配。
 */
class LyfclawApiErrorTest {
    @Test
    fun `api error exposes auth failure by code`() {
        assertTrue(LyfclawApiError(401, "List sessions", "").isAuthFailure)
        assertTrue(LyfclawApiError(403, "Switch model", "denied").isAuthFailure)
        assertFalse(LyfclawApiError(409, "Switch branch", "no branch").isAuthFailure)
        assertFalse(LyfclawApiError(500, "List bots", "boom").isAuthFailure)
    }

    @Test
    fun `api error message keeps op code and trimmed body`() {
        val e = LyfclawApiError(404, "Read doc", "not found")
        assertEquals("not found", e.body)
        assertTrue(e.message!!.startsWith("Read doc failed: 404"))
    }

    @Test
    fun `isLyfclawAuthFailure covers api and sse paths`() {
        assertTrue(LyfclawApiError(401, "x").isLyfclawAuthFailure())
        assertTrue(SseConnectException(403, "SSE connect failed: HTTP 403").isLyfclawAuthFailure())
        // 非 401/403 的 SSE 建连失败（如 404 会话不存在）不算认证失败 → 走退避重连
        assertFalse(SseConnectException(404, "SSE connect failed: HTTP 404").isLyfclawAuthFailure())
        // 文本里含 "401" 但结构上不是认证失败——旧文本匹配会误判，结构化判定不受影响
        assertFalse(IllegalStateException("Upload audio failed: 401? no, 409").isLyfclawAuthFailure())
        assertFalse(LyfclawNetworkError("List models", Exception("boom")).isLyfclawAuthFailure())
    }

    @Test
    fun `sse auth exception is distinct type`() {
        val e = LyfclawSseAuthException("lyfclaw bot 推送订阅认证失败（HTTP 401）")
        assertTrue(e is Exception)
        assertFalse(e.isLyfclawAuthFailure())
        assertEquals("lyfclaw bot 推送订阅认证失败（HTTP 401）", e.message)
    }
}
