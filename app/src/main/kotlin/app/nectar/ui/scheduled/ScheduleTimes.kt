package app.nectar.ui.scheduled

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** A one-tap send time offered in the schedule sheet. */
data class QuickTime(val label: String, val atMillis: Long)

private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dayFormat = DateTimeFormatter.ofPattern("EEE d MMM")

/**
 * Suggestions based on the phone's clock and time zone: in an hour, this
 * evening (if it's still before 7 pm), tomorrow morning, and Monday morning
 * when Monday isn't already tomorrow.
 */
fun quickTimes(now: ZonedDateTime = ZonedDateTime.now()): List<QuickTime> = buildList {
    val inHour = now.plusHours(1).truncatedTo(ChronoUnit.MINUTES)
    add(QuickTime("In 1 hour", inHour.toMillis()))
    if (now.toLocalTime().isBefore(LocalTime.of(19, 0))) {
        add(QuickTime("This evening", now.with(LocalTime.of(20, 0)).toMillis()))
    }
    val tomorrow = now.toLocalDate().plusDays(1)
    add(QuickTime("Tomorrow morning", tomorrow.atTime(9, 0).atZone(now.zone).toMillis()))
    val monday = now.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY))
    if (monday != tomorrow) {
        add(QuickTime("Monday morning", monday.atTime(9, 0).atZone(now.zone).toMillis()))
    }
}

/** "Today 3:00 pm", "Tomorrow 9:00 am" or "Mon 15 Dec, 9:00 am". */
fun formatScheduleTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(millis).atZone(zone)
    val today = LocalDate.now(zone)
    val day = when (at.toLocalDate()) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> at.format(dayFormat) + ","
    }
    return "$day ${at.format(timeFormat)}"
}

private fun ZonedDateTime.toMillis() = toInstant().toEpochMilli()
