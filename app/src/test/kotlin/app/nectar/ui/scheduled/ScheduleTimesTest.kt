package app.nectar.ui.scheduled

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduleTimesTest {
    private val brisbane = ZoneId.of("Australia/Brisbane")

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0) = ZonedDateTime.of(y, m, d, h, min, 0, 0, brisbane)

    @Test
    fun afternoonOffersEveningTomorrowAndMonday() {
        // Wednesday 16 Dec 2026, 2:15 pm
        val times = quickTimes(at(2026, 12, 16, 14, 15))
        assertEquals(listOf("In 1 hour", "This evening", "Tomorrow morning", "Monday morning"), times.map { it.label })
        assertEquals(at(2026, 12, 16, 15, 15).toInstant().toEpochMilli(), times[0].atMillis)
        assertEquals(at(2026, 12, 16, 20).toInstant().toEpochMilli(), times[1].atMillis)
        assertEquals(at(2026, 12, 17, 9).toInstant().toEpochMilli(), times[2].atMillis)
        assertEquals(at(2026, 12, 21, 9).toInstant().toEpochMilli(), times[3].atMillis)
    }

    @Test
    fun lateSundaySkipsEveningAndDuplicateMonday() {
        // Sunday 20 Dec 2026, 9 pm: tomorrow is Monday.
        val times = quickTimes(at(2026, 12, 20, 21))
        assertEquals(listOf("In 1 hour", "Tomorrow morning"), times.map { it.label })
    }
}
