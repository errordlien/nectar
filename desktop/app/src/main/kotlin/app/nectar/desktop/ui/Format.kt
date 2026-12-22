package app.nectar.desktop.ui

// Copied from the Android app (app/src/main/kotlin/app/nectar/ui/Format.kt).
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val dayMonthFormat = DateTimeFormatter.ofPattern("d MMM")
private val dayMonthYearFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")

/** Room-list style: time today, weekday this week, otherwise the date. */
fun formatListTimestamp(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val dateTime = Instant.ofEpochMilli(millis).atZone(zone)
    val today = LocalDate.now(zone)
    val date = dateTime.toLocalDate()
    return when {
        date == today -> dateTime.format(timeFormat)
        date.isAfter(today.minusDays(7)) -> dateTime.format(weekdayFormat)
        date.year == today.year -> dateTime.format(dayMonthFormat)
        else -> dateTime.format(dayMonthYearFormat)
    }
}

fun formatTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(timeFormat)

/** Timeline day divider: "Today", "Yesterday" or a full date. */
fun formatDay(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(dateFormat)
    }
}

fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}
