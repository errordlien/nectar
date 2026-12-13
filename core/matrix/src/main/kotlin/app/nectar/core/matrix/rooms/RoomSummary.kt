package app.nectar.core.matrix.rooms

/**
 * One row of the chat list. Carries the identifiers contact merging will need
 * later (DM partner ids via [heroIds], [isDirect]), not just display text.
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
    val lastMessage: String?,
    val lastMessageSender: String?,
    val lastMessageTimestampMillis: Long?,
    val unreadMessages: Int,
    val unreadMentions: Int,
    val isMarkedUnread: Boolean,
) {
    val hasUnread: Boolean get() = unreadMessages > 0 || unreadMentions > 0 || isMarkedUnread
}

/** Server-side filters the SDK applies to the room list. */
enum class RoomFilter { All, People, Groups, Unread, Favourites, Invites }

data class RoomListState(
    val rooms: List<RoomSummary> = emptyList(),
    /** False until the first sync has told us how many rooms there are. */
    val loaded: Boolean = false,
)
