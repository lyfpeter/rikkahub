package me.rerere.rikkahub.service

import org.junit.Assert.assertEquals
import org.junit.Test

class LyfclawConnectorsTest {

    @Test
    fun `裸 token 原样返回`() {
        assertEquals("abc123", extractLyfclawCredential("abc123"))
        assertEquals("abc123", extractLyfclawCredential("  abc123  "))
    }

    @Test
    fun `整条授权回跳地址自动提取 token`() {
        val url = "https://openapi.baidu.com/oauth/2.0/login_success#access_token=27.xyz.abc&expires_in=2592000"
        assertEquals("27.xyz.abc", extractLyfclawCredential(url))
    }

    @Test
    fun `带问号的参数形式同样可提取`() {
        assertEquals("tok", extractLyfclawCredential("https://x/cb?access_token=tok&state=1"))
    }

    @Test
    fun `只粘 access_token 片段也能提取`() {
        assertEquals("tok", extractLyfclawCredential("access_token=tok"))
    }

    @Test
    fun `空输入与不含 token 的文本不误判`() {
        assertEquals("", extractLyfclawCredential("   "))
        assertEquals("随便一段文本", extractLyfclawCredential("随便一段文本"))
    }
}
