package app.nectar.core.matrix.pins

import org.json.JSONObject

/** Whether a message was pinned or unpinned, and when that last changed. */
data class PinRecord(val pinned: Boolean, val atMillis: Long)

/**
 * One chat's pins that aren't in the room's own pinned list, by event id: the
 * ones you made where the room won't let you pin for everyone, and the ones
 * bridges told us about.
 *
 * An unpinned message keeps a record, so an older "pinned" notice further back
 * in the history can't pin it again. For each message the latest change wins,
 * so copies from several devices can be merged in any order.
 */
data class PinRecords(val byEvent: Map<String, PinRecord> = emptyMap()) {

    val pinned: Set<String> get() = byEvent.filterValues { it.pinned }.keys

    fun merge(other: PinRecords): PinRecords {
        val all = HashMap(byEvent)
        for ((id, theirs) in other.byEvent) {
            val ours = all[id]
            if (ours == null || theirs.beats(ours)) all[id] = theirs
        }
        if (all == byEvent) return this
        return PinRecords(all.newest(MAX_PINNED, pinned = true) + all.newest(MAX_UNPINNED, pinned = false))
    }

    /** The change that pins or unpins [eventId] now, even if another device's clock is ahead. */
    fun change(eventId: String, pinned: Boolean, nowMillis: Long): PinRecords =
        PinRecords(mapOf(eventId to PinRecord(pinned, maxOf(nowMillis, (byEvent[eventId]?.atMillis ?: 0) + 1))))

    fun encode(): String = JSONObject().put("version", VERSION).put(
        "events",
        JSONObject().also { events ->
            byEvent.forEach { (id, r) -> events.put(id, JSONObject().put("pinned", r.pinned).put("ts", r.atMillis)) }
        },
    ).toString()

    companion object {
        private const val VERSION = 1

        // About 100 bytes each, which keeps the event well under the usual 64 KiB limit.
        internal const val MAX_PINNED = 200
        internal const val MAX_UNPINNED = 100

        /** Unreadable content counts as empty; so does an entry that isn't a record. */
        fun decode(json: String?): PinRecords {
            val events = json?.let { runCatching { JSONObject(it) }.getOrNull() }?.optJSONObject("events") ?: return PinRecords()
            val records = HashMap<String, PinRecord>()
            for (id in events.keys()) {
                val record = events.optJSONObject(id) ?: continue
                if (record.has("pinned") && record.has("ts")) records[id] = PinRecord(record.optBoolean("pinned"), record.optLong("ts"))
            }
            return PinRecords(records)
        }

        /** Networks report whole seconds, so on a tie unpinned wins, whichever is seen first. */
        private fun PinRecord.beats(other: PinRecord): Boolean =
            atMillis > other.atMillis || atMillis == other.atMillis && !pinned && other.pinned

        private fun Map<String, PinRecord>.newest(count: Int, pinned: Boolean): Map<String, PinRecord> =
            entries.filter { it.value.pinned == pinned }
                .sortedWith(compareByDescending<Map.Entry<String, PinRecord>> { it.value.atMillis }.thenBy { it.key })
                .take(count).associate { it.toPair() }
    }
}
