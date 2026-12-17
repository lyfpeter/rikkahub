package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawScheduleRun
import me.rerere.rikkahub.service.LyfclawScheduleTask
import org.junit.Assert.assertEquals
import org.junit.Test

class LyfclawScheduleStateTest {
    private fun task(id: String, enabled: Int? = 1) = LyfclawScheduleTask(
        id = id,
        enabled = enabled,
    )

    private fun run(id: String, status: String?) = LyfclawScheduleRun(
        runId = id,
        status = status,
    )

    @Test
    fun `summary counts total active and paused with missing enabled treated as active`() {
        val summary = scheduleTaskSummary(
            listOf(
                task("a", enabled = 1),
                task("b", enabled = 0),
                task("c", enabled = null),
            )
        )

        assertEquals(3, summary.total)
        assertEquals(2, summary.active)
        assertEquals(1, summary.paused)
    }

    @Test
    fun `task filters split active and paused`() {
        val tasks = listOf(
            task("active-1", enabled = 1),
            task("paused", enabled = 0),
            task("active-2", enabled = null),
        )

        assertEquals(
            listOf("active-1", "paused", "active-2"),
            filterScheduleTasks(tasks, ScheduleTaskFilter.All).map { it.id }
        )
        assertEquals(
            listOf("active-1", "active-2"),
            filterScheduleTasks(tasks, ScheduleTaskFilter.Active).map { it.id }
        )
        assertEquals(listOf("paused"), filterScheduleTasks(tasks, ScheduleTaskFilter.Paused).map { it.id })
    }

    @Test
    fun `run status maps known server values and keeps unknown separate`() {
        assertEquals(ScheduleRunStatus.Success, scheduleRunStatus("success"))
        assertEquals(ScheduleRunStatus.Success, scheduleRunStatus("ok"))
        assertEquals(ScheduleRunStatus.Success, scheduleRunStatus("delivered"))
        assertEquals(ScheduleRunStatus.Running, scheduleRunStatus("running"))
        assertEquals(ScheduleRunStatus.Failed, scheduleRunStatus("failed"))
        assertEquals(ScheduleRunStatus.Abandoned, scheduleRunStatus("abandoned"))
        assertEquals(ScheduleRunStatus.Success, scheduleRunStatus("  SUCCESS  "))
        assertEquals(ScheduleRunStatus.Unknown, scheduleRunStatus("timed_out"))
        assertEquals(ScheduleRunStatus.Unknown, scheduleRunStatus(null))
        assertEquals(ScheduleRunStatus.Unknown, scheduleRunStatus(""))
    }

    @Test
    fun `problem filter contains only failed and abandoned`() {
        val runs = listOf(
            run("s", "success"),
            run("f", "failed"),
            run("a", "abandoned"),
            run("r", "running"),
            run("u", "mystery"),
        )

        assertEquals(
            listOf("f", "a"),
            filterScheduleRuns(runs, ScheduleRunFilter.Problem).map { it.runId },
        )
        assertEquals(
            listOf("s"),
            filterScheduleRuns(runs, ScheduleRunFilter.Success).map { it.runId },
        )
        assertEquals(
            listOf("r"),
            filterScheduleRuns(runs, ScheduleRunFilter.Running).map { it.runId },
        )
        assertEquals(5, filterScheduleRuns(runs, ScheduleRunFilter.All).size)
    }

    @Test
    fun `unknown runs are not misclassified by any narrowed filter`() {
        val unknown = listOf(run("u", "mystery"), run("n", null))

        assertEquals(emptyList<LyfclawScheduleRun>(), filterScheduleRuns(unknown, ScheduleRunFilter.Success))
        assertEquals(emptyList<LyfclawScheduleRun>(), filterScheduleRuns(unknown, ScheduleRunFilter.Problem))
        assertEquals(emptyList<LyfclawScheduleRun>(), filterScheduleRuns(unknown, ScheduleRunFilter.Running))
    }

    @Test
    fun `run filter counts are based on the full run list`() {
        val runs = listOf(
            run("s", "ok"),
            run("f", "failed"),
            run("a", "abandoned"),
            run("r", "running"),
            run("u", "mystery"),
        )

        val counts = scheduleRunCounts(runs)

        assertEquals(5, counts[ScheduleRunFilter.All])
        assertEquals(1, counts[ScheduleRunFilter.Success])
        assertEquals(2, counts[ScheduleRunFilter.Problem])
        assertEquals(1, counts[ScheduleRunFilter.Running])
    }
}
