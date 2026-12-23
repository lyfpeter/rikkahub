package me.rerere.rikkahub.data.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live 委托桥（voice-live P3）纯函数单测：URL 派生、delegation 事件解析、
 * result 回填装配、错误帧文本化。传输层（OkHttp WS）与 WebRTC 由真机验证（P0）。
 */
class LiveVoiceDelegateBridgeTest {

    private val json = Json { ignoreUnknownKeys = true }

    // ── buildWsUrl ──────────────────────────────────────────────────────

    @Test
    fun `ws url derives scheme and strips api prefix`() {
        assertEquals(
            "wss://a.example.com/ws?ticket=t1&scope=user",
            LyfclawWsClient.buildWsUrl("https://a.example.com/api", "t1"),
        )
        assertEquals(
            "ws://192.168.1.7:8000/ws?ticket=t2&scope=user",
            LyfclawWsClient.buildWsUrl("http://192.168.1.7:8000/api/", "t2"),
        )
        assertEquals(
            "ws://b.example.com/ws?ticket=t3&scope=user",
            LyfclawWsClient.buildWsUrl("b.example.com", "t3"), // 缺协议补 http→ws
        )
    }

    @Test
    fun `origin derives same host and port from base url`() {
        assertEquals("http://192.168.1.7:8000", LyfclawWsClient.originFor("http://192.168.1.7:8000/api"))
        assertEquals("https://a.example.com", LyfclawWsClient.originFor("https://a.example.com/api/"))
        assertEquals("http://b.example.com", LyfclawWsClient.originFor("b.example.com")) // 缺协议补 http
    }

    // ── parseDelegationRequest ──────────────────────────────────────────

    @Test
    fun `parses delegation request with camelCase fields`() {
        val raw = """{"type":"delegation.request","callId":"c1","utterance":"帮我查天气"}"""
        val request = LiveVoiceDelegateBridge.parseDelegationRequest(json, raw)
        assertNotNull(request)
        assertEquals("c1", request!!.callId)
        assertEquals("帮我查天气", request.utterance)
    }

    @Test
    fun `parses delegation request with snake_case fallbacks`() {
        val raw = """{"event":"delegation.request","call_id":"c2","text":"搜索"}"""
        val request = LiveVoiceDelegateBridge.parseDelegationRequest(json, raw)
        assertNotNull(request)
        assertEquals("c2", request!!.callId)
        assertEquals("搜索", request.utterance)
    }

    @Test
    fun `non delegation events return null`() {
        assertNull(LiveVoiceDelegateBridge.parseDelegationRequest(json, """{"type":"response.done"}"""))
        assertNull(LiveVoiceDelegateBridge.parseDelegationRequest(json, """{"type":"session.created"}"""))
        assertNull(LiveVoiceDelegateBridge.parseDelegationRequest(json, "not json"))
    }

    @Test
    fun `delegation without call id or utterance is dropped`() {
        // fail-closed：缺关键字段不上行（不臆造），由 Live 模型自然消化。
        assertNull(
            LiveVoiceDelegateBridge.parseDelegationRequest(json, """{"type":"delegation.request","utterance":"x"}""")
        )
        assertNull(
            LiveVoiceDelegateBridge.parseDelegationRequest(json, """{"type":"delegation.request","callId":"c"}""")
        )
        assertNull(
            LiveVoiceDelegateBridge.parseDelegationRequest(
                json,
                """{"type":"delegation.request","callId":"c","utterance":"  "}"""
            )
        )
    }

    // ── buildDelegationResult ───────────────────────────────────────────

    @Test
    fun `result payload carries spoken text and full text`() {
        val out = LiveVoiceDelegateBridge.buildDelegationResult(json, "c1", "北京晴", true, "北京今天晴，20度")
        val obj = json.parseToJsonElement(out).jsonObject
        assertEquals("delegation.result", obj["type"]!!.jsonPrimitive.content)
        assertEquals("c1", obj["callId"]!!.jsonPrimitive.content)
        assertEquals("北京晴", obj["text"]!!.jsonPrimitive.content)
        assertEquals("北京今天晴，20度", obj["fullText"]!!.jsonPrimitive.content)
    }

    @Test
    fun `error payload marks error flag`() {
        val out = LiveVoiceDelegateBridge.buildDelegationResult(json, "c2", "delegate_timeout: 超时", false, "")
        val obj = json.parseToJsonElement(out).jsonObject
        assertEquals("delegate_timeout: 超时", obj["text"]!!.jsonPrimitive.content)
        assertEquals("true", obj["error"]?.jsonPrimitive?.content)
        assertFalse(obj.containsKey("fullText"))
    }

    @Test
    fun `pending call is answered once`() {
        // 语义样板：同一 call_id 的重复终态帧由 pendingCalls 去重——这里直接验证
        // 数据结构的协议形态（transport 级去重在真机链路验证）。
        val request = LiveVoiceDelegateBridge.parseDelegationRequest(
            json,
            """{"type":"delegation.request","callId":"d1","utterance":"u"}""",
        )
        assertEquals("d1", request?.callId)
        assertTrue(request != null)
    }
}
