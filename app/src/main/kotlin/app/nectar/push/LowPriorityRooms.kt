package app.nectar.push

import android.content.Context

/**
 * Chats marked low priority (the Matrix `m.lowpriority` tag), remembered on
 * the device so a push can be routed to the silent section even when the
 * session isn't ready yet (cold start, "Open Nectar to read it" placeholders).
 *
 * The tag itself lives on the homeserver and syncs to every client; this is
 * only a cache of it, refreshed each time a push looks the room up and
 * whenever the user flips the switch in Nectar.
 */
object LowPriorityRooms {
    private const val PREFS = "low_priority_rooms"
    private const val KEY_ROOMS = "rooms"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun contains(context: Context, roomId: String): Boolean =
        prefs(context).getStringSet(KEY_ROOMS, emptySet())!!.contains(roomId)

    @Synchronized
    fun set(context: Context, roomId: String, lowPriority: Boolean) {
        val current = prefs(context).getStringSet(KEY_ROOMS, emptySet())!!
        if ((roomId in current) == lowPriority) return
        // Never mutate the set SharedPreferences handed out.
        val updated = if (lowPriority) current + roomId else current - roomId
        prefs(context).edit().putStringSet(KEY_ROOMS, updated).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
