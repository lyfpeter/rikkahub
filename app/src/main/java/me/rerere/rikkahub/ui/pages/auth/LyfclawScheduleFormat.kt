package me.rerere.rikkahub.ui.pages.auth

import me.rerere.rikkahub.service.LyfclawScheduleTask
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Placeholder shown when a timestamp or description is unavailable. */
const val SCHEDULE_EMPTY_VALUE = "—"

/**
 * Display-only description of a task schedule.
 *
 * Kept free of Android resources so it can be unit-tested; the page maps each case to a
 * localized string. Parsing never invents cron semantics: anything outside the simple
 * supported shapes falls back to [Raw] with the original expression.
 */
sealed interface ScheduleDescription {
    data class Daily(val hour: Int, val minute: Int) : ScheduleDescription

    data class Weekly(val dayOfWeek: DayOfWeek, val hour: Int, val minute: Int) : ScheduleDescription

    data class Monthly(val dayOfMonth: Int, val hour: Int, val minute: Int) : ScheduleDescription

    data class Hourly(val minute: Int) : ScheduleDescription

    data class RunAt(val text: String) : ScheduleDescription

    data class Raw(val text: String) : ScheduleDescription

    data object Empty : ScheduleDescription
}

/** True when the row's SQLite int flag means enabled (missing flag defaults to enabled). */
fun isScheduleEnabled(task: LyfclawScheduleTask): Boolean = (task.enabled ?: 1) != 0

/**
 * Describe [task] for display. `run_at` wins over `expr`; unknown shapes return the raw cron.
 */
fun describeSchedule(task: LyfclawScheduleTask): ScheduleDescription =
    describeSchedule(runAt = task.runAt, expr = task.expr)

fun describeSchedule(runAt: String?, expr: String?): ScheduleDescription {
    val runAtText = runAt?.trim().orEmpty()
    if (runAtText.isNotEmpty()) return ScheduleDescription.RunAt(runAtText)

    val exprText = expr.orEmpty()
    if (exprText.isBlank()) return ScheduleDescription.Empty
    return parseSimpleCron(exprText)
}

private fun parseSimpleCron(expr: String): ScheduleDescription {
    val raw = expr.trim()
    if (raw != expr) return ScheduleDescription.Raw(expr)

    // Only accept the canonical single-space separated 5-field form. Multiple spaces or
    // tabs are treated as unsupported and shown verbatim instead of being reinterpreted.
    val parts = raw.split(" ")
    if (parts.size != 5 || parts.any { it.isEmpty() }) return ScheduleDescription.Raw(expr)

    val minute = parts[0].toIntOrNull()?.takeIf { it in 0..59 } ?: return ScheduleDescription.Raw(expr)
    val hourField = parts[1]
    val dayOfMonthField = parts[2]
    val monthField = parts[3]
    val dayOfWeekField = parts[4]

    if (hourField == "*" && dayOfMonthField == "*" && monthField == "*" && dayOfWeekField == "*") {
        return ScheduleDescription.Hourly(minute)
    }

    val hour = hourField.toIntOrNull()?.takeIf { it in 0..23 } ?: return ScheduleDescription.Raw(expr)
    if (monthField != "*") return ScheduleDescription.Raw(expr)

    if (dayOfMonthField == "*" && dayOfWeekField == "*") {
        return ScheduleDescription.Daily(hour, minute)
    }
    if (dayOfMonthField == "*" && dayOfWeekField != "*") {
        val dayOfWeek = parseDayOfWeek(dayOfWeekField) ?: return ScheduleDescription.Raw(expr)
        return ScheduleDescription.Weekly(dayOfWeek, hour, minute)
    }
    if (dayOfMonthField != "*" && dayOfWeekField == "*") {
        val dayOfMonth = dayOfMonthField.toIntOrNull()?.takeIf { it in 1..31 }
            ?: return ScheduleDescription.Raw(expr)
        return ScheduleDescription.Monthly(dayOfMonth, hour, minute)
    }
    return ScheduleDescription.Raw(expr)
}

private fun parseDayOfWeek(field: String): DayOfWeek? = when (field.toIntOrNull()) {
    0, 7 -> DayOfWeek.SUNDAY
    in 1..6 -> DayOfWeek.of(field.toInt())
    else -> null
}

private val scheduleTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/** Format an epoch-seconds timestamp for display; missing/zero/invalid values show a dash. */
fun formatScheduleTime(
    epochSeconds: Double?,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    if (epochSeconds == null || !epochSeconds.isFinite() || epochSeconds <= 0.0) {
        return SCHEDULE_EMPTY_VALUE
    }
    return runCatching {
        scheduleTimeFormatter.withZone(zone).format(Instant.ofEpochSecond(epochSeconds.toLong()))
    }.getOrDefault(SCHEDULE_EMPTY_VALUE)
}

fun nextRunLabel(
    nextRun: Double?,
    zone: ZoneId = ZoneId.systemDefault(),
): String = formatScheduleTime(nextRun, zone)
