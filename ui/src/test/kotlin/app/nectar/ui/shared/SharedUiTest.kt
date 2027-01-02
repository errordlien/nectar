package app.nectar.ui.shared

import androidx.compose.ui.unit.IntSize
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both apps build these, so they're tested once, in each app's test run. */
class SharedUiTest {
    @Test
    fun durationsAndSizes() {
        assertEquals("0:00", formatDuration(-5))
        assertEquals("2:05", formatDuration(125_900))
        assertEquals("900 B", formatFileSize(900))
        assertEquals("2 KB", formatFileSize(2048))
    }

    @Test
    fun dayDividers() {
        val zone = ZoneId.of("Australia/Brisbane")
        fun noon(date: LocalDate) = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val today = LocalDate.now(zone)
        assertEquals("Today", formatDay(noon(today), zone))
        assertEquals("Yesterday", formatDay(noon(today.minusDays(1)), zone))
    }

    @Test
    fun mapProjectionRoundTrips() {
        val world = 256.0 * 1024
        assertEquals(153.0251, xToLon(lonToX(153.0251, world), world), 1e-6)
        assertEquals(-27.4698, yToLat(latToY(-27.4698, world), world), 1e-6)
    }

    @Test
    fun tilesCoverTheView() {
        val tiles = visibleTiles(1000.0, 1000.0, IntSize(300, 200), 4)
        assertTrue(tiles.any { it.x == 3 && it.y == 3 })
        assertTrue(visibleTiles(1000.0, 1000.0, IntSize.Zero, 4).isEmpty())
    }

    @Test
    fun replyCounts() {
        assertEquals("1 reply", repliesLabel(1))
        assertEquals("3 replies", repliesLabel(3))
    }
}
