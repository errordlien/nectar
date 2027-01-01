package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One room's loaded timeline, as input to [MergedTimeline]. */
data class TimelineSource(
    val roomId: String,
    val network: Network?,
    /** Oldest first, as [ConversationTimeline.entries] gives them. */
    val entries: List<TimelineEntry>,
    val reachedStart: Boolean,
)

/**
 * Interleaves the timelines of every room you share with one (linked)
 * person into a single conversation, Beeper-style.
 *
 * Each room paginates on its own, so one room may have history loaded much
 * further back than another. Showing all of it would put a long run of one
 * network's old messages above a gap where the other network's messages
 * haven't loaded yet. So the merged view stops at the [cutoff]: the newest of
 * the oldest loaded timestamps among rooms that still have more history.
 * Everything after it is complete across all rooms.
 */
object MergedTimeline {

    fun merge(sources: List<TimelineSource>, zone: ZoneId = ZoneId.systemDefault()): List<TimelineEntry> {
        val cutoff = cutoff(sources)
        val items = ArrayList<Pair<Long, TimelineEntry>>()
        sources.forEach { source ->
            source.entries.forEach { entry ->
                val tagged: TimelineEntry? = when (entry) {
                    is TimelineEntry.Message -> entry.copy(
                        key = key(source.roomId, entry.key),
                        roomId = source.roomId,
                        network = source.network,
                    )
                    is TimelineEntry.Notice -> entry.copy(key = key(source.roomId, entry.key))
                    // Re-derived below for the merged order; per-room markers would be misplaced.
                    is TimelineEntry.DayDivider, is TimelineEntry.ReadMarker, is TimelineEntry.TimelineStart -> null
                    // Only made from the merged list, for drawing it.
                    is TimelineEntry.ThreadActivity -> null
                }
                val ts = tagged?.let(::timestamp) ?: return@forEach
                if (cutoff != null && ts < cutoff) return@forEach
                items += ts to tagged
            }
        }
        // Stable: equal timestamps keep source order, and each room's own order.
        items.sortBy { it.first }

        val out = ArrayList<TimelineEntry>(items.size + 8)
        if (sources.isNotEmpty() && sources.all { it.reachedStart }) out += TimelineEntry.TimelineStart("merged|start")
        var day: LocalDate? = null
        items.forEach { (ts, entry) ->
            val d = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
            if (d != day) {
                day = d
                out += TimelineEntry.DayDivider("merged|day|$d", ts)
            }
            out += entry
        }
        return out
    }

    /**
     * Messages older than this are hidden until the other rooms catch up.
     * Null when nothing needs hiding.
     */
    fun cutoff(sources: List<TimelineSource>): Long? =
        sources.filter { !it.reachedStart }.mapNotNull { oldest(it) }.maxOrNull()

    /**
     * Rooms to load older history from: the ones holding the [cutoff] back,
     * plus any that haven't loaded anything yet.
     */
    fun roomsToPaginate(sources: List<TimelineSource>): List<String> {
        val cutoff = cutoff(sources)
        return sources.filter { !it.reachedStart }
            .filter { s -> oldest(s).let { it == null || it == cutoff } }
            .map { it.roomId }
    }

    /**
     * Where a new message goes when you haven't picked a network: the room of
     * the newest message from the other person, so you answer where they last
     * wrote. Falls back to wherever you last wrote, then null.
     */
    fun defaultSendRoom(entries: List<TimelineEntry>): String? {
        val messages = entries.asReversed().asSequence().filterIsInstance<TimelineEntry.Message>().filter { it.roomId != null }
        return messages.firstOrNull { !it.isOwn }?.roomId ?: messages.firstOrNull()?.roomId
    }

    private fun key(roomId: String, key: String) = "$roomId|$key"

    private fun oldest(source: TimelineSource): Long? = source.entries.firstNotNullOfOrNull { e ->
        when (e) {
            is TimelineEntry.Message, is TimelineEntry.Notice -> timestamp(e)
            else -> null
        }
    }

    private fun timestamp(entry: TimelineEntry): Long? = when (entry) {
        is TimelineEntry.Message -> entry.timestampMillis
        is TimelineEntry.Notice -> entry.timestampMillis
        is TimelineEntry.DayDivider -> entry.timestampMillis
        else -> null
    }
}
