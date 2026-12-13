package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.rooms.RoomSummary

/**
 * One row of the people-first chat list: either an ordinary room, or every
 * DM you have with one (merged) person, across networks.
 */
data class ChatListItem(
    /** Stable list key: `person:<key>` or the room id. */
    val key: String,
    /** Most recently active first; [primary] is what the row previews. */
    val rooms: List<RoomSummary>,
    val person: Person?,
) {
    val primary: RoomSummary get() = rooms.first()
    val name: String get() = person?.name ?: primary.name
    val avatarUrl: String? get() = person?.avatarUrl ?: primary.avatarUrl
    val unreadMessages: Int get() = rooms.sumOf { it.unreadMessages }
    val unreadMentions: Int get() = rooms.sumOf { it.unreadMentions }
    val isMarkedUnread: Boolean get() = rooms.any { it.isMarkedUnread }
    val hasUnread: Boolean get() = rooms.any { it.hasUnread }

    /** The network each room is on, when we know it. */
    fun network(roomId: String): Network? =
        person?.identities?.firstOrNull { roomId in it.roomIds }?.network
}

object ChatListGrouping {
    /**
     * Collapses DMs that belong to the same person into one item, placed where
     * that person's most recent room is. [rooms] must already be sorted by
     * recency (as the SDK gives them); everything else keeps its order.
     */
    fun group(rooms: List<RoomSummary>, contacts: ContactsState, mergeEnabled: Boolean = true): List<ChatListItem> {
        if (!mergeEnabled) return rooms.map { ChatListItem(it.roomId, listOf(it), null) }
        val items = ArrayList<ChatListItem>(rooms.size)
        val indexByPerson = HashMap<String, Int>()
        rooms.forEach { room ->
            // Contacts only hold one-to-one rooms, including heroless ones the
            // directory resolved from the member list.
            val person = if (!room.isInvite) contacts.personForRoom(room.roomId) else null
            if (person == null) {
                items += ChatListItem(room.roomId, listOf(room), null)
                return@forEach
            }
            val existing = indexByPerson[person.key]
            if (existing == null) {
                indexByPerson[person.key] = items.size
                items += ChatListItem("person:${person.key}", listOf(room), person)
            } else {
                val item = items[existing]
                items[existing] = item.copy(rooms = item.rooms + room)
            }
        }
        return items
    }
}
