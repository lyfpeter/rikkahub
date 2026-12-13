package me.rerere.rikkahub

import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery
import me.rerere.rikkahub.ui.components.ui.decodeProviderSetting
import me.rerere.rikkahub.ui.components.ui.encodeForShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ShareSheetTest {
    @Test
    fun `share round trip should restore OpenAI settings without models`() {
        val originalId = Uuid.random()
        val original = ProviderSetting.OpenAI(
            id = originalId,
            enabled = true,
            name = "Test OpenAI",
            models = listOf(
                Model(
                    id = Uuid.random(),
                    displayName = "gpt-4",
                )
            ),
            apiKey = "sk-test-key",
            baseUrl = "https://api.openai.com/v1",
            chatCompletionsPath = "/chat/completions",
            useResponseApi = false,
            quotaQuery = QuotaQuery(enabled = false)
        )

        val encoded = original.encodeForShare()
        val decoded = decodeProviderSetting(encoded)

        assertTrue(decoded is ProviderSetting.OpenAI)
        val decodedOpenAI = decoded as ProviderSetting.OpenAI
        assertEquals(originalId, decodedOpenAI.id)
        assertEquals("Test OpenAI", decodedOpenAI.name)
        assertEquals("sk-test-key", decodedOpenAI.apiKey)
        assertEquals("https://api.openai.com/v1", decodedOpenAI.baseUrl)
        assertTrue(decodedOpenAI.models.isEmpty())
    }

    @Test
    fun `decode should handle quota query`() {
        val query = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/custom/credits",
            resultPath = "data.balance"
        )
        val original = ProviderSetting.OpenAI(
            id = Uuid.random(),
            enabled = true,
            name = "Test with Balance",
            models = emptyList(),
            apiKey = "test-key",
            baseUrl = "https://api.test.com",
            quotaQuery = query
        )

        val encoded = original.encodeForShare()
        val decoded = decodeProviderSetting(encoded) as ProviderSetting.OpenAI

        assertEquals(query, decoded.quotaQuery)
    }

    @Test
    fun `decode should migrate balance option from older versions`() {
        val json = """{"type":"openai","id":"${Uuid.random()}","name":"Old","apiKey":"k",""" +
            """"baseUrl":"https://api.test.com","balanceOption":{"enabled":true,"apiPath":"/custom/credits","resultPath":"data.balance"}}"""
        val encoded = "ai-provider:v1:" + kotlin.io.encoding.Base64.encode(json.encodeToByteArray())

        val decoded = decodeProviderSetting(encoded) as ProviderSetting.OpenAI

        assertEquals(
            QuotaQuery(enabled = true, url = "{{baseUrl}}/custom/credits", resultPath = "data.balance"),
            decoded.quotaQuery
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode should throw exception for invalid prefix`() {
        decodeProviderSetting("invalid-string")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode should throw exception for wrong version`() {
        decodeProviderSetting("ai-provider:v2:somedata")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode should throw exception for invalid base64`() {
        decodeProviderSetting("ai-provider:v1:not-valid-base64!!!")
    }

    @Test
    fun `encode and decode should be reversible`() {
        val providers = listOf(
            ProviderSetting.OpenAI(
                name = "OpenAI Test",
                apiKey = "key1",
                baseUrl = "url1"
            ),
            ProviderSetting.OpenAI(
                name = "OpenAI Test 2",
                apiKey = "key2",
                baseUrl = "https://generativelanguage.googleapis.com/v1beta"
            ),
            ProviderSetting.OpenAI(
                name = "Claude Compatible",
                apiKey = "key3",
                baseUrl = "https://api.anthropic.com/v1"
            )
        )

        providers.forEach { original ->
            val encoded = original.encodeForShare()
            val decoded = decodeProviderSetting(encoded)

            assertEquals(original.id, decoded.id)
            assertEquals(original.name, decoded.name)
            assertEquals(original.enabled, decoded.enabled)
        }
    }
}
