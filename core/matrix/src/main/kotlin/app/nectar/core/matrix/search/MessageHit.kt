package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.TimelineEntry
import kotlin.math.abs

/** One message found by [MessageSearch], with the chat it's in. */
data class MessageHit(
    val room: RoomSummary,
    val eventId: String,
    val senderId: String,
    val senderName: String?,
    val isOwn: Boolean,
    val timestampMillis: Long,
    val text: String,
) {
    val target: MessageTarget get() = MessageTarget(room.roomId, eventId, timestampMillis)

    fun network(contacts: ContactsState, ownUserId: String): Network =
        contacts.personForRoom(room.roomId)?.identities?.firstOrNull { room.roomId in it.roomIds }?.network
            ?: Network.forRoom(room, ownUserId)
            ?: Network.Matrix

    /** Whether the chat list's own filters would show this hit's chat. */
    fun fits(filter: RoomFilter, network: Network?, contacts: ContactsState, ownUserId: String): Boolean {
        val oneToOne = room.isDirect || contacts.personForRoom(room.roomId) != null
        val fitsFilter = when (filter) {
            RoomFilter.All -> true
            RoomFilter.People -> oneToOne
            RoomFilter.Groups -> !oneToOne
            RoomFilter.Unread -> room.hasUnread
            RoomFilter.Favourites -> room.isFavourite
            RoomFilter.Invites -> false
        }
        return fitsFilter && (network == null || network(contacts, ownUserId) == network)
    }

    companion object {
        /** Both sources as one list, newest first. A message found twice keeps its [local] copy. */
        fun merge(local: List<MessageHit>, server: List<MessageHit>): List<MessageHit> =
            (local + server).distinctBy { it.eventId }.sortedByDescending { it.timestampMillis }
    }
}

data class MessageSearchState(
    /** What [hits] are for; trails the search box while a search runs. */
    val query: String = "",
    val hits: List<MessageHit> = emptyList(),
    val searching: Boolean = false,
    val endReached: Boolean = false,
    /** Neither this device nor the server could search. */
    val failed: Boolean = false,
    /** Older messages are still being fetched for the first time, so results may be incomplete. */
    val indexing: Boolean = false,
)

/** Where to open a chat: at a found message instead of at the latest one. */
data class MessageTarget(val roomId: String, val eventId: String, val timestampMillis: Long) {
    /**
     * Where the message is in [entries], or -1 if none are loaded. The index
     * knows an edited message by its edit, which the timeline folds into the
     * original, so without an exact match this is the closest one in time.
     */
    fun indexIn(entries: List<TimelineEntry>): Int {
        val exact = entries.indexOfFirst { (it as? TimelineEntry.Message)?.shows(EventRef.Remote(eventId)) == true }
        if (exact >= 0) return exact
        return entries.withIndex()
            .mapNotNull { (i, e) -> (e as? TimelineEntry.Message)?.let { i to abs(it.timestampMillis - timestampMillis) } }
            .minByOrNull { it.second }?.first ?: -1
    }
}
