package app.nectar.core.matrix.rooms

import app.nectar.core.matrix.contacts.looksLikeBridgeBot

/** A member the SDK picked to represent a room (for a DM, the other person). */
data class RoomHero(val userId: String, val displayName: String?, val avatarUrl: String?)

/**
 * One row of the chat list. Carries what contact merging keys on (the DM
 * partner via [heroes], [isDirect], bridge bots via [serviceMemberIds]), not
 * just display text.
 */
data class RoomSummary(
    val roomId: String,
    val name: String,
    val avatarUrl: String?,
    val isDirect: Boolean,
    val isInvite: Boolean,
    val isFavourite: Boolean,
    /** User ids the SDK picked to represent the room; for a DM, the other person. */
    val heroIds: List<String>,
    val heroes: List<RoomHero> = emptyList(),
    /** Bots that declared themselves service members (MSC4171), e.g. bridge bots. */
    val serviceMemberIds: List<String> = emptyList(),
    val lastMessage: String?,
    val lastMessageSender: String?,
    val lastMessageTimestampMillis: Long?,
    val unreadMessages: Int,
    val unreadMentions: Int,
    val isMarkedUnread: Boolean,
    /** You picked "Mute" for this room. */
    val isMuted: Boolean = false,
    val isLowPriority: Boolean = false,
    val isEncrypted: Boolean = false,
) {
    val hasUnread: Boolean get() = unreadMessages > 0 || unreadMentions > 0 || isMarkedUnread

    /**
     * The one other human in a DM, ignoring bridge bots. Null for groups, or
     * when the SDK hasn't told us who's in the room yet.
     */
    val dmPartner: RoomHero?
        get() {
            if (!isDirect || isInvite) return null
            val people = heroes.filter { it.userId !in serviceMemberIds && !looksLikeBridgeBot(it.userId) }
            return people.singleOrNull()
        }
}

/** Server-side filters the SDK applies to the room list. */
enum class RoomFilter { All, People, Groups, Unread, Favourites, Invites }

data class RoomListState(
    val rooms: List<RoomSummary> = emptyList(),
    /** False until the first sync has told us how many rooms there are. */
    val loaded: Boolean = false,
)
