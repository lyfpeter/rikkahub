package me.rerere.rikkahub.data.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpServiceCatalogTest {

    @Test
    fun `blank query groups every service in category order`() {
        val grouped = McpServiceCatalog.grouped()

        assertEquals(McpServiceCategory.entries.toList(), grouped.keys.toList())
        assertEquals(McpServiceCatalog.services.size, grouped.values.sumOf { it.size })
        assertTrue(grouped.values.none { it.isEmpty() })
    }

    @Test
    fun `name filter keeps only matched services`() {
        val grouped = McpServiceCatalog.grouped("地图")
        val matched = grouped.values.flatten()

        assertTrue(matched.isNotEmpty())
        assertTrue(matched.all { it.name.contains("地图") })
        assertEquals(McpServiceCatalog.services.count { it.name.contains("地图") }, matched.size)
    }

    @Test
    fun `name filter is case insensitive`() {
        val grouped = McpServiceCatalog.grouped("MASTERGO")

        assertEquals(listOf("mastergo"), grouped.values.flatten().map { it.id })
    }

    @Test
    fun `categories without matches are dropped`() {
        val grouped = McpServiceCatalog.grouped("瑞幸")

        assertEquals(setOf(McpServiceCategory.TRAVEL_LIFE), grouped.keys)
    }

    @Test
    fun `no match returns an empty map`() {
        assertTrue(McpServiceCatalog.grouped("no-such-service-xyz").isEmpty())
    }

    @Test
    fun `whitespace query behaves like a blank query`() {
        val grouped = McpServiceCatalog.grouped("   ")

        assertEquals(McpServiceCatalog.services.size, grouped.values.sumOf { it.size })
    }
}
