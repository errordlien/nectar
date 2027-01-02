package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network

/** One of the rooms behind a chat, and the network it's on (null for plain Matrix or unknown). */
data class ChatRoom(val roomId: String, val network: Network?)

/** Where new messages in a merged chat go; [automatic] when it follows the conversation rather than a pick. */
data class SendRoute(val roomId: String, val network: Network, val automatic: Boolean)

/**
 * The rules for a chat made of several rooms (a linked contact): what it
 * shows, and which room each thing you do goes to. The Android chat screen
 * and [MergedConversation] (Windows) both follow these, so they can't differ.
 *
 * The first of the rooms is the one that was opened.
 */
object MergedRouting {

    /** What the chat shows: one room's own timeline, or all of them interleaved. */
    fun entries(sources: List<TimelineSource>): List<TimelineEntry> = when (sources.size) {
        0 -> emptyList()
        1 -> sources[0].entries
        else -> MergedTimeline.merge(sources)
    }

    /** The networks you can send on; empty for a plain chat. */
    fun options(rooms: List<ChatRoom>): List<SendRoute> =
        if (rooms.size < 2) emptyList() else rooms.map { SendRoute(it.roomId, it.network ?: Network.Matrix, automatic = false) }

    /**
     * Where a new (non-reply) message goes: the [chosen] network, else the one
     * they last wrote on. Null for a plain chat.
     */
    fun route(rooms: List<ChatRoom>, chosen: String?, entries: List<TimelineEntry>): SendRoute? {
        if (rooms.size < 2) return null
        val picked = chosen?.takeIf { c -> rooms.any { it.roomId == c } }
        val room = picked ?: MergedTimeline.defaultSendRoom(entries) ?: rooms.first().roomId
        return SendRoute(room, rooms.firstOrNull { it.roomId == room }?.network ?: Network.Matrix, automatic = picked == null)
    }

    /**
     * The room holding the message [ref]: from what's [shown], else from
     * [older], noted while looking further back. Null if neither has it.
     */
    fun roomOf(ref: EventRef, shown: List<TimelineEntry>, older: Map<EventRef, String>): String? =
        shown.firstNotNullOfOrNull { e -> (e as? TimelineEntry.Message)?.takeIf { it.id == ref }?.roomId } ?: older[ref]

    /** The one of [parts] for [roomId], else the opened room's. Null only when there are none. */
    fun <T> pick(parts: List<T>, roomId: String?, roomOf: (T) -> String): T? =
        parts.firstOrNull { roomOf(it) == roomId } ?: parts.firstOrNull()
}
