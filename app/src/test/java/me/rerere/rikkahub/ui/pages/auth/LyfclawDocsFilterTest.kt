package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawChatService
import org.junit.Assert.assertEquals
import org.junit.Test

class LyfclawDocsFilterTest {

    private val docs = listOf(
        doc(name = "guides/setup.md", title = "Setup Guide"),
        doc(name = "plans/saas-tenant-model.md", title = "SaaS Tenant Model"),
        doc(name = "CHANGELOG.md", title = "Changelog"),
    )

    private fun doc(name: String, title: String) = LyfclawChatService.LyfclawDocInfo(
        name = name,
        title = title,
    )

    @Test
    fun `blank query keeps every document in order`() {
        assertEquals(docs, filterDocs(docs, ""))
        assertEquals(docs, filterDocs(docs, "   "))
    }

    @Test
    fun `matches title case insensitively`() {
        assertEquals(listOf("guides/setup.md"), filterDocs(docs, "setup").map { it.name })
    }

    @Test
    fun `matches path case insensitively`() {
        assertEquals(
            listOf("plans/saas-tenant-model.md"),
            filterDocs(docs, "SAAS-TENANT").map { it.name },
        )
    }

    @Test
    fun `no match returns an empty list`() {
        assertEquals(emptyList<LyfclawChatService.LyfclawDocInfo>(), filterDocs(docs, "missing"))
    }
}
