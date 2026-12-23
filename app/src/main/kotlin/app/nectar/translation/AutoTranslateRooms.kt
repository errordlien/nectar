package app.nectar.translation

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Chats whose messages are translated as you read them. Kept on this phone
 * only, like the languages it needs.
 */
object AutoTranslateRooms {
    private const val PREFS = "auto_translate_rooms"
    private const val KEY_ROOMS = "rooms"

    @Volatile private var rooms: MutableStateFlow<Set<String>>? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun flow(context: Context): MutableStateFlow<Set<String>> = rooms ?: synchronized(this) {
        rooms ?: MutableStateFlow(prefs(context).getStringSet(KEY_ROOMS, emptySet())!!.toSet()).also { rooms = it }
    }

    fun state(context: Context): StateFlow<Set<String>> = flow(context)

    /** Turns it on or off for a chat: one room, or every room of a linked contact. */
    fun set(context: Context, roomIds: Collection<String>, on: Boolean) = save(context) { if (on) it + roomIds else it - roomIds.toSet() }

    fun clear(context: Context) = save(context) { emptySet() }

    @Synchronized
    private fun save(context: Context, change: (Set<String>) -> Set<String>) {
        val state = flow(context)
        val next = change(state.value)
        if (next == state.value) return
        prefs(context).edit().putStringSet(KEY_ROOMS, next).apply()
        state.value = next
    }
}
