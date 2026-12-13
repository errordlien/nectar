package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MergedTimelineTest {

    private val day = 86_400_000L
    private val utc = ZoneOffset.UTC

    private fun msg(key: String, ts: Long, own: Boolean = false) = TimelineEntry.Message(
        key = key, id = EventRef.Remote("\$$key"), senderId = if (own) "@me:hs" else "@them:hs", senderName = null,
        senderAvatarUrl = null, isOwn = own, timestampMillis = ts, body = MessageBody.Text(key), isEdited = false,
        reactions = emptyList(), sendState = SendState.Sent,
    )

    private fun source(room: String, network: Network, vararg entries: TimelineEntry, start: Boolean = true) =
        TimelineSource(room, network, entries.toList(), start)

    @Test fun `interleaves rooms by time and tags each message with its network`() {
        val merged = MergedTimeline.merge(
            listOf(
                source("!wa", Network.WhatsApp, TimelineEntry.DayDivider("d", 0), msg("a", 10), msg("c", 30)),
                source("!sig", Network.Signal, TimelineEntry.ReadMarker("r"), msg("b", 20)),
            ),
            utc,
        )
        val messages = merged.filterIsInstance<TimelineEntry.Message>()
        assertEquals(listOf("!wa|a", "!sig|b", "!wa|c"), messages.map { it.key })
        assertEquals(listOf(Network.WhatsApp, Network.Signal, Network.WhatsApp), messages.map { it.network })
        assertEquals("!sig", messages[1].roomId)
        // One start marker and one day divider of our own; per-room markers dropped.
        assertTrue(merged.first() is TimelineEntry.TimelineStart)
        assertEquals(1, merged.count { it is TimelineEntry.DayDivider })
        assertEquals(0, merged.count { it is TimelineEntry.ReadMarker })
    }

    @Test fun `adds a day divider whenever the day changes`() {
        val merged = MergedTimeline.merge(
            listOf(
                source("!wa", Network.WhatsApp, msg("a", 10), msg("c", 2 * day + 5)),
                source("!sig", Network.Signal, msg("b", day + 5)),
            ),
            utc,
        )
        assertEquals(3, merged.count { it is TimelineEntry.DayDivider })
        assertTrue(merged[1] is TimelineEntry.DayDivider)
    }

    @Test fun `hides history older than what every unfinished room has loaded`() {
        val sources = listOf(
            // WhatsApp has loaded far back, Signal only from 500.
            source("!wa", Network.WhatsApp, msg("old", 100), msg("mid", 600), start = false),
            source("!sig", Network.Signal, msg("s", 500), msg("t", 700), start = false),
        )
        assertEquals(500L, MergedTimeline.cutoff(sources))
        val keys = MergedTimeline.merge(sources, utc).filterIsInstance<TimelineEntry.Message>().map { it.key }
        assertEquals(listOf("!sig|s", "!wa|mid", "!sig|t"), keys)
        assertEquals(listOf("!sig"), MergedTimeline.roomsToPaginate(sources))
        // No start marker while history remains.
        assertTrue(MergedTimeline.merge(sources, utc).none { it is TimelineEntry.TimelineStart })
    }

    @Test fun `a room at its start doesn't hold the others back`() {
        val sources = listOf(
            source("!wa", Network.WhatsApp, msg("old", 100), start = false),
            source("!sig", Network.Signal, msg("s", 500), start = true),
        )
        assertEquals(100L, MergedTimeline.cutoff(sources))
        assertEquals(2, MergedTimeline.merge(sources, utc).count { it is TimelineEntry.Message })
    }

    @Test fun `empty rooms that still have history are paginated`() {
        val sources = listOf(
            source("!wa", Network.WhatsApp, msg("a", 100), start = false),
            source("!sig", Network.Signal, start = false),
        )
        assertEquals(listOf("!wa", "!sig"), MergedTimeline.roomsToPaginate(sources))
    }

    @Test fun `replies default to where they last wrote, then where you did`() {
        val merged = MergedTimeline.merge(
            listOf(
                source("!wa", Network.WhatsApp, msg("a", 10), msg("mine", 40, own = true)),
                source("!sig", Network.Signal, msg("b", 20)),
            ),
            utc,
        )
        assertEquals("!sig", MergedTimeline.defaultSendRoom(merged))

        val onlyMine = MergedTimeline.merge(listOf(source("!wa", Network.WhatsApp, msg("m", 1, own = true))), utc)
        assertEquals("!wa", MergedTimeline.defaultSendRoom(onlyMine))
        assertNull(MergedTimeline.defaultSendRoom(emptyList()))
    }
}
