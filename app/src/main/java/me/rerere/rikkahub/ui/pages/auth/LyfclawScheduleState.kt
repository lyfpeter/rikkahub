package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawScheduleTask

/** Automations 任务列表筛选。 */
enum class ScheduleTaskFilter { All, Active, Paused }

/** 已加载任务的摘要计数；缺失 enabled 按启用处理，与 [isScheduleEnabled] 同口径。 */
data class ScheduleTaskSummary(
    val total: Int,
    val active: Int,
    val paused: Int,
)

fun scheduleTaskSummary(tasks: List<LyfclawScheduleTask>): ScheduleTaskSummary {
    val active = tasks.count(::isScheduleEnabled)
    return ScheduleTaskSummary(
        total = tasks.size,
        active = active,
        paused = tasks.size - active,
    )
}

fun filterScheduleTasks(
    tasks: List<LyfclawScheduleTask>,
    filter: ScheduleTaskFilter,
): List<LyfclawScheduleTask> = when (filter) {
    ScheduleTaskFilter.All -> tasks
    ScheduleTaskFilter.Active -> tasks.filter(::isScheduleEnabled)
    ScheduleTaskFilter.Paused -> tasks.filterNot(::isScheduleEnabled)
}

/** 运行状态按服务端事实归一；未知值保持 Unknown，不臆造成功或失败。 */
enum class ScheduleRunStatus { Success, Running, Failed, Abandoned, Unknown }

enum class ScheduleRunFilter { All, Success, Problem, Running }

fun scheduleRunStatus(raw: String?): ScheduleRunStatus = when (raw?.trim()?.lowercase()) {
    "success", "ok", "delivered" -> ScheduleRunStatus.Success
    "running" -> ScheduleRunStatus.Running
    "failed" -> ScheduleRunStatus.Failed
    "abandoned" -> ScheduleRunStatus.Abandoned
    else -> ScheduleRunStatus.Unknown
}

fun filterScheduleRuns(
    runs: List<LyfclawScheduleRun>,
    filter: ScheduleRunFilter,
): List<LyfclawScheduleRun> = when (filter) {
    ScheduleRunFilter.All -> runs
    ScheduleRunFilter.Success -> runs.filter { scheduleRunStatus(it.status) == ScheduleRunStatus.Success }
    ScheduleRunFilter.Problem -> runs.filter {
        scheduleRunStatus(it.status).let { status ->
            status == ScheduleRunStatus.Failed || status == ScheduleRunStatus.Abandoned
        }
    }
    ScheduleRunFilter.Running -> runs.filter { scheduleRunStatus(it.status) == ScheduleRunStatus.Running }
}

/** 各运行筛选项数量，始终基于运行全集。Unknown 只计入 All。 */
fun scheduleRunCounts(runs: List<LyfclawScheduleRun>): Map<ScheduleRunFilter, Int> {
    val statuses = runs.map { scheduleRunStatus(it.status) }
    return linkedMapOf(
        ScheduleRunFilter.All to runs.size,
        ScheduleRunFilter.Success to statuses.count { it == ScheduleRunStatus.Success },
        ScheduleRunFilter.Problem to statuses.count {
            it == ScheduleRunStatus.Failed || it == ScheduleRunStatus.Abandoned
        },
        ScheduleRunFilter.Running to statuses.count { it == ScheduleRunStatus.Running },
    )
}
