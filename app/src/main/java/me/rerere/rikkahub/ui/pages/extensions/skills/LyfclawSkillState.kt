package me.rerere.rikkahub.ui.pages.extensions.skills

import me.rerere.rikkahub.service.LyfclawSkill

/** 技能在能力页上的展示状态。`hasSkillMd=false` 优先于禁用。 */
enum class LyfclawSkillStatus { Enabled, NeedsSetup, Disabled }

/** 技能状态筛选。 */
enum class LyfclawSkillFilter { All, Enabled, NeedsSetup, Disabled }

/** 技能归属分组：`bot` 为空的平台内置技能，或当前 Bot 已安装的技能。 */
enum class LyfclawSkillGroup { PlatformBuiltIn, Installed }

fun statusOf(skill: LyfclawSkill): LyfclawSkillStatus = when {
    !skill.hasSkillMd -> LyfclawSkillStatus.NeedsSetup
    !skill.enabled -> LyfclawSkillStatus.Disabled
    else -> LyfclawSkillStatus.Enabled
}

fun LyfclawSkillFilter.matches(status: LyfclawSkillStatus): Boolean = when (this) {
    LyfclawSkillFilter.All -> true
    LyfclawSkillFilter.Enabled -> status == LyfclawSkillStatus.Enabled
    LyfclawSkillFilter.NeedsSetup -> status == LyfclawSkillStatus.NeedsSetup
    LyfclawSkillFilter.Disabled -> status == LyfclawSkillStatus.Disabled
}

/** 按名称 / 描述 / 来源过滤，大小写不敏感；query 为空时只应用状态筛选。 */
fun applyFilter(
    skills: List<LyfclawSkill>,
    query: String,
    filter: LyfclawSkillFilter,
): List<LyfclawSkill> {
    val keyword = query.trim()
    return skills.filter { skill ->
        filter.matches(statusOf(skill)) &&
            (keyword.isEmpty() ||
                skill.name.contains(keyword, ignoreCase = true) ||
                skill.description.contains(keyword, ignoreCase = true) ||
                skill.source.contains(keyword, ignoreCase = true))
    }
}

/** 按归属分组，组内保持后端返回顺序；空分组不返回。 */
fun groupSkills(skills: List<LyfclawSkill>): Map<LyfclawSkillGroup, List<LyfclawSkill>> {
    val grouped = linkedMapOf<LyfclawSkillGroup, MutableList<LyfclawSkill>>()
    skills.forEach { skill ->
        val group = if (skill.bot.isBlank()) {
            LyfclawSkillGroup.PlatformBuiltIn
        } else {
            LyfclawSkillGroup.Installed
        }
        grouped.getOrPut(group) { mutableListOf() }.add(skill)
    }
    return grouped
}

/** 各筛选项数量，始终基于技能全集，不受当前 query 影响。 */
fun countsByFilter(skills: List<LyfclawSkill>): Map<LyfclawSkillFilter, Int> {
    val statuses = skills.map(::statusOf)
    return linkedMapOf(
        LyfclawSkillFilter.All to skills.size,
        LyfclawSkillFilter.Enabled to statuses.count { it == LyfclawSkillStatus.Enabled },
        LyfclawSkillFilter.NeedsSetup to statuses.count { it == LyfclawSkillStatus.NeedsSetup },
        LyfclawSkillFilter.Disabled to statuses.count { it == LyfclawSkillStatus.Disabled },
    )
}
