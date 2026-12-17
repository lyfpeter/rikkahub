package me.rerere.rikkahub.ui.pages.extensions.skills

import me.rerere.rikkahub.service.LyfclawSkill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyfclawSkillStateTest {
    private fun skill(
        name: String,
        description: String = "",
        source: String = "",
        bot: String = "bot-a",
        enabled: Boolean = true,
        hasSkillMd: Boolean = true,
    ) = LyfclawSkill(
        name = name,
        description = description,
        source = source,
        bot = bot,
        enabled = enabled,
        hasSkillMd = hasSkillMd,
    )

    @Test
    fun `status maps four hasSkillMd and enabled combinations`() {
        assertEquals(
            LyfclawSkillStatus.NeedsSetup,
            statusOf(skill("missing-md", enabled = false, hasSkillMd = false)),
        )
        assertEquals(
            LyfclawSkillStatus.NeedsSetup,
            statusOf(skill("missing-md-enabled", enabled = true, hasSkillMd = false)),
        )
        assertEquals(
            LyfclawSkillStatus.Disabled,
            statusOf(skill("disabled", enabled = false, hasSkillMd = true)),
        )
        assertEquals(
            LyfclawSkillStatus.Enabled,
            statusOf(skill("enabled", enabled = true, hasSkillMd = true)),
        )
    }

    @Test
    fun `applyFilter searches name description and source case insensitively`() {
        val skills = listOf(
            skill(name = "Weather", description = "forecast lookup"),
            skill(name = "Search", description = "Web search helper"),
            skill(name = "Contacts", description = "address book", source = "Builtin:Contacts"),
        )

        assertEquals(listOf("Weather"), applyFilter(skills, "weather", LyfclawSkillFilter.All).map { it.name })
        assertEquals(listOf("Search"), applyFilter(skills, "WEB SEARCH", LyfclawSkillFilter.All).map { it.name })
        assertEquals(listOf("Contacts"), applyFilter(skills, "builtin:", LyfclawSkillFilter.All).map { it.name })
        assertEquals(skills, applyFilter(skills, "   ", LyfclawSkillFilter.All))
    }

    @Test
    fun `applyFilter combines query and status filter`() {
        val skills = listOf(
            skill(name = "alpha-enabled", enabled = true),
            skill(name = "alpha-disabled", enabled = false),
            skill(name = "alpha-setup", enabled = true, hasSkillMd = false),
        )

        assertEquals(
            listOf("alpha-enabled"),
            applyFilter(skills, "alpha", LyfclawSkillFilter.Enabled).map { it.name },
        )
        assertEquals(
            listOf("alpha-disabled"),
            applyFilter(skills, "alpha", LyfclawSkillFilter.Disabled).map { it.name },
        )
        assertEquals(
            listOf("alpha-setup"),
            applyFilter(skills, "alpha", LyfclawSkillFilter.NeedsSetup).map { it.name },
        )
    }

    @Test
    fun `countsByFilter uses full skill set independent of query`() {
        val skills = listOf(
            skill("enabled", enabled = true),
            skill("disabled", enabled = false),
            skill("setup", enabled = false, hasSkillMd = false),
            skill("setup-enabled", enabled = true, hasSkillMd = false),
        )

        val counts = countsByFilter(skills)

        assertEquals(4, counts[LyfclawSkillFilter.All])
        assertEquals(1, counts[LyfclawSkillFilter.Enabled])
        assertEquals(2, counts[LyfclawSkillFilter.NeedsSetup])
        assertEquals(1, counts[LyfclawSkillFilter.Disabled])
    }

    @Test
    fun `groupSkills splits platform builtin from installed and keeps order`() {
        val skills = listOf(
            skill(name = "installed-a", bot = "bot-a"),
            skill(name = "builtin-a", bot = ""),
            skill(name = "installed-b", bot = "bot-a"),
            skill(name = "builtin-b", bot = "   "),
        )

        val grouped = groupSkills(skills)

        assertEquals(
            listOf("builtin-a", "builtin-b"),
            grouped.getValue(LyfclawSkillGroup.PlatformBuiltIn).map { it.name },
        )
        assertEquals(
            listOf("installed-a", "installed-b"),
            grouped.getValue(LyfclawSkillGroup.Installed).map { it.name },
        )
    }

    @Test
    fun `groupSkills omits empty groups`() {
        val grouped = groupSkills(listOf(skill(name = "installed", bot = "bot-a")))

        assertTrue(grouped.containsKey(LyfclawSkillGroup.Installed))
        assertFalse(grouped.containsKey(LyfclawSkillGroup.PlatformBuiltIn))
    }
}
