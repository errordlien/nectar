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
    /** Joined members including you; 0 when the SDK doesn't know yet. */
    val joinedMembers: Long = 0,
) {
    val hasUnread: Boolean get() = unreadMessages > 0 || unreadMentions > 0 || isMarkedUnread

    /**
     * The one other human in a one-to-one chat, ignoring bridge bots. Null for
     * groups, or when the SDK hasn't told us who's in the room yet.
     *
     * Bridges don't always flag their DM portals as direct (`m.direct` is only
     * set with double puppeting), so a room of just you, one person and maybe
     * the bridge bot counts too. Otherwise those chats could never be linked.
     */
    val dmPartner: RoomHero?
        get() {
            if (isInvite) return null
            val people = heroes.filter { it.userId !in serviceMemberIds && !looksLikeBridgeBot(it.userId) }
            val partner = people.singleOrNull() ?: return null
            return when {
                isDirect -> partner
                joinedMembers in 2..MAX_ONE_TO_ONE_MEMBERS && heroes.size.toLong() <= joinedMembers - 1 -> partner
                else -> null
            }
        }

    /** True for a chat with exactly one other person (see [dmPartner]). */
    val isOneToOne: Boolean get() = dmPartner != null

    /**
     * Could be one-to-one, but sync didn't name the other person: Synapse's
     * sliding sync only sends heroes for rooms without a name, and bridges
     * usually name their DM portals. Contacts then look at the member list.
     */
    val needsMemberLookup: Boolean
        get() = !isInvite && dmPartner == null &&
            heroes.none { it.userId !in serviceMemberIds && !looksLikeBridgeBot(it.userId) } &&
            (joinedMembers in 2..MAX_ONE_TO_ONE_MEMBERS || (isDirect && joinedMembers == 0L))

    private companion object {
        /** You, the other person and a bridge bot. */
        const val MAX_ONE_TO_ONE_MEMBERS = 3L
    }
}

/** A joined member, for working out who a heroless one-to-one chat is with. */
internal data class MemberHero(val hero: RoomHero, val isService: Boolean)

/** Server-side filters the SDK applies to the room list. */
enum class RoomFilter { All, People, Groups, Unread, Favourites, Invites }

data class RoomListState(
    val rooms: List<RoomSummary> = emptyList(),
    /** False until the first sync has told us how many rooms there are. */
    val loaded: Boolean = false,
)
