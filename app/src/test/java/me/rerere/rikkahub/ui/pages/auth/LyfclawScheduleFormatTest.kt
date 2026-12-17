package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawScheduleTask
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

class LyfclawScheduleFormatTest {

    private fun task(
        runAt: String? = null,
        expr: String? = null,
        nextRun: Double? = null,
    ): LyfclawScheduleTask = LyfclawScheduleTask(
        id = "task_1",
        expr = expr,
        runAt = runAt,
        nextRun = nextRun,
    )

    @Test
    fun `daily cron`() {
        assertEquals(
            ScheduleDescription.Daily(hour = 9, minute = 0),
            describeSchedule(task(expr = "0 9 * * *")),
        )
    }

    @Test
    fun `weekly cron`() {
        assertEquals(
            ScheduleDescription.Weekly(dayOfWeek = DayOfWeek.MONDAY, hour = 9, minute = 30),
            describeSchedule(task(expr = "30 9 * * 1")),
        )
    }

    @Test
    fun `weekly cron treats seven as sunday`() {
        assertEquals(
            ScheduleDescription.Weekly(dayOfWeek = DayOfWeek.SUNDAY, hour = 9, minute = 0),
            describeSchedule(task(expr = "0 9 * * 7")),
        )
    }

    @Test
    fun `monthly cron`() {
        assertEquals(
            ScheduleDescription.Monthly(dayOfMonth = 1, hour = 9, minute = 0),
            describeSchedule(task(expr = "0 9 1 * *")),
        )
    }

    @Test
    fun `hourly cron`() {
        assertEquals(
            ScheduleDescription.Hourly(minute = 0),
            describeSchedule(task(expr = "0 * * * *")),
        )
    }

    @Test
    fun `run_at wins over expr`() {
        assertEquals(
            ScheduleDescription.RunAt("2026-01-02T09:00:00"),
            describeSchedule(
                task(
                    runAt = "2026-01-02T09:00:00",
                    expr = "0 9 * * *",
                ),
            ),
        )
    }

    @Test
    fun `multiple spaces fall back to raw expression`() {
        assertEquals(
            ScheduleDescription.Raw("0  9 * * *"),
            describeSchedule(task(expr = "0  9 * * *")),
        )
    }

    @Test
    fun `unparseable cron falls back to raw expression`() {
        assertEquals(
            ScheduleDescription.Raw("*/5 * * * *"),
            describeSchedule(task(expr = "*/5 * * * *")),
        )
        assertEquals(
            ScheduleDescription.Raw("0 9 * JAN *"),
            describeSchedule(task(expr = "0 9 * JAN *")),
        )
    }

    @Test
    fun `empty task has empty description`() {
        assertEquals(ScheduleDescription.Empty, describeSchedule(task()))
    }

    @Test
    fun `next run zero and missing fall back to dash`() {
        assertEquals(SCHEDULE_EMPTY_VALUE, nextRunLabel(0.0))
        assertEquals(SCHEDULE_EMPTY_VALUE, nextRunLabel(null))
        assertEquals(SCHEDULE_EMPTY_VALUE, nextRunLabel(-1.0))
        assertEquals(SCHEDULE_EMPTY_VALUE, nextRunLabel(Double.NaN))
    }

    @Test
    fun `next run formats a valid timestamp`() {
        val epoch = Instant.parse("2026-01-02T09:05:00Z").epochSecond.toDouble()
        assertEquals("01-02 09:05", nextRunLabel(epoch, ZoneId.of("UTC")))
    }

    @Test
    fun `missing enabled defaults to enabled`() {
        assertEquals(true, isScheduleEnabled(LyfclawScheduleTask(id = "t1")))
        assertEquals(true, isScheduleEnabled(LyfclawScheduleTask(id = "t1", enabled = 1)))
        assertEquals(false, isScheduleEnabled(LyfclawScheduleTask(id = "t1", enabled = 0)))
    }

    @Test
    fun `clearing a custom name sends an explicit empty name`() {
        val edit = buildScheduleEdit(
            task = LyfclawScheduleTask(
                id = "t1",
                name = "Custom",
                expr = "0 9 * * *",
                message = "prompt",
            ),
            isRunAt = false,
            nameValue = "  ",
            scheduleValue = "0 9 * * *",
            messageValue = "prompt",
        )

        assertEquals("", edit.name)
        assertEquals(null, edit.cronExpr)
        assertEquals(null, edit.runAt)
        assertEquals(null, edit.message)
    }

    @Test
    fun `message change keeps an unchanged explicit name`() {
        val edit = buildScheduleEdit(
            task = LyfclawScheduleTask(
                id = "t1",
                name = "Custom",
                expr = "0 9 * * *",
                message = "old prompt",
            ),
            isRunAt = false,
            nameValue = "Custom",
            scheduleValue = "0 9 * * *",
            messageValue = "new prompt",
        )

        assertEquals("Custom", edit.name)
        assertEquals("new prompt", edit.message)
    }

    @Test
    fun `unchanged settings produce an empty update`() {
        val edit = buildScheduleEdit(
            task = LyfclawScheduleTask(
                id = "t1",
                name = "Custom",
                expr = "0 9 * * *",
                message = "prompt",
            ),
            isRunAt = false,
            nameValue = "Custom",
            scheduleValue = "0 9 * * *",
            messageValue = "prompt",
        )

        assertEquals(null, edit.name)
        assertEquals(null, edit.cronExpr)
        assertEquals(null, edit.runAt)
        assertEquals(null, edit.message)
    }

    @Test
    fun `run at tasks update run at instead of cron expression`() {
        val edit = buildScheduleEdit(
            task = LyfclawScheduleTask(
                id = "t1",
                runAt = "2026-01-02T09:00:00",
                message = "prompt",
            ),
            isRunAt = true,
            nameValue = "",
            scheduleValue = "2026-01-03T09:00:00",
            messageValue = "prompt",
        )

        assertEquals(null, edit.name)
        assertEquals(null, edit.cronExpr)
        assertEquals("2026-01-03T09:00:00", edit.runAt)
        assertEquals(null, edit.message)
    }
}
