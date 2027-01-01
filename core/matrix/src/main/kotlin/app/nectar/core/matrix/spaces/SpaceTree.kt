package app.nectar.core.matrix.spaces

import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.SpaceBridge
import app.nectar.core.matrix.rooms.RoomSummary

/**
 * A group of chats: a Matrix space, so it's on all your devices and in other
 * Matrix apps too. Spaces nest two deep here; anything deeper counts towards
 * the sub-space it's in.
 */
data class Space(
    val id: String,
    val name: String,
    val avatarUrl: String?,
    /** What's directly in it, apart from [subspaces]. Can include chats you haven't joined. */
    val roomIds: Set<String>,
    val subspaces: List<Space> = emptyList(),
    /** Kept by a bridge, such as a WhatsApp community: the bridge decides what's in it. */
    val fromBridge: Boolean = false,
    /** You may add and remove chats and rename it. */
    val canEdit: Boolean = false,
    /** The network of the bridge that keeps it; null for your own. */
    val network: Network? = null,
    /**
     * Set when the bridge keeps every chat of one account of yours in here, and
     * says which account. With one account on a network, that's the same chats
     * as the network itself.
     */
    val account: String? = null,
) {
    /** Everything in it, sub-spaces included. */
    val allRoomIds: Set<String> by lazy { subspaces.flatMapTo(HashSet(roomIds)) { it.allRoomIds } }
}

/** One space as the SDK lists it: top-level ones, each followed by its sub-spaces. */
internal data class ListedSpace(
    val id: String,
    val name: String,
    val avatarUrl: String?,
    val isTopLevel: Boolean,
    /** Direct children of a top-level space; for a sub-space, everything below it. Includes the ids of spaces. */
    val descendants: List<String>,
)

/** Where the spaces go in a list that has the networks too. See [SpaceTree.besideNetworks]. */
data class SpacesByNetwork(val own: List<Space>, val inNetwork: Map<Network, List<Space>>)

internal data class SpaceEdit(val spaceId: String, val roomId: String)

object SpaceTree {

    internal fun build(listed: List<ListedSpace>, editable: Set<String>, bridges: Map<String, SpaceBridge>): List<Space> {
        val spaceIds = listed.mapTo(HashSet()) { it.id }
        fun ListedSpace.toSpace(bridge: SpaceBridge?, subspaces: List<Space> = emptyList()) = Space(
            id = id,
            name = name,
            avatarUrl = avatarUrl,
            roomIds = descendants.filterTo(LinkedHashSet()) { it !in spaceIds },
            subspaces = subspaces,
            fromBridge = bridge != null,
            canEdit = id in editable && bridge == null,
            network = bridge?.network,
            account = bridge?.account,
        )
        val tree = ArrayList<Space>()
        var i = 0
        while (i < listed.size) {
            val top = listed[i++]
            val below = ArrayList<ListedSpace>()
            while (i < listed.size && !listed[i].isTopLevel) below += listed[i++]
            val bridge = bridges[top.id]
            // What's inside a bridge's space is the bridge's too.
            tree += top.toSpace(bridge, below.map { it.toSpace(bridges[it.id] ?: bridge?.copy(account = null)) })
        }
        return tree
    }

    /** [spaces] with chats put in (true) or taken out (false), by space and chat. */
    internal fun withEdits(spaces: List<Space>, edits: Map<SpaceEdit, Boolean>): List<Space> =
        if (edits.isEmpty()) spaces else spaces.map { space ->
            val here = edits.filterKeys { it.spaceId == space.id }
            space.copy(
                roomIds = space.roomIds.filterTo(LinkedHashSet()) { here[SpaceEdit(space.id, it)] != false } + here.filterValues { it }.keys.map { it.roomId },
                subspaces = withEdits(space.subspaces, edits),
            )
        }

    /** Your own first, then the bridges', each by name. */
    internal fun sort(spaces: List<Space>): List<Space> =
        spaces.sortedWith(compareBy<Space> { it.fromBridge }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .map { if (it.subspaces.size < 2) it else it.copy(subspaces = sort(it.subspaces)) }

    /**
     * Splits [spaces] for a list that shows [networks] as well, so nothing is
     * in it twice: your own, and under each network the groups its bridge keeps
     * (WhatsApp communities, Discord servers). The space a bridge fills with all
     * of an account's chats is left out, unless you have several accounts
     * there. Groups of a network that isn't listed go with your own.
     */
    fun besideNetworks(spaces: List<Space>, networks: Collection<Network>): SpacesByNetwork {
        val accounts = spaces.filter { it.account != null }.groupBy { it.network }.mapValues { (_, same) -> same.distinctBy { it.account }.size }
        val own = ArrayList<Space>()
        val inNetwork = LinkedHashMap<Network, List<Space>>()
        spaces.forEach { space ->
            val network = space.network
            val groups = space.subspaces.filter { it.account == null }
            when {
                network == null -> own += space
                network !in networks -> if (space.account == null) own += space else own += groups
                else -> {
                    val shown = if (space.account == null || (accounts[network] ?: 0) > 1) listOf(space) + groups else groups
                    if (shown.isNotEmpty()) inNetwork[network] = inNetwork[network].orEmpty() + shown
                }
            }
        }
        // Accounts first; both parts keep their order.
        return SpacesByNetwork(own, inNetwork.mapValues { (_, shown) -> shown.sortedBy { it.account == null } })
    }

    /**
     * Leaves out spaces that only hold chats [shows] hides, so one profile
     * doesn't list another's. Spaces with no chats you're in always stay.
     */
    internal fun visible(spaces: List<Space>, known: Map<String, RoomSummary>, shows: (RoomSummary) -> Boolean): List<Space> =
        spaces.mapNotNull { space ->
            val rooms = space.allRoomIds.mapNotNull { known[it] }
            if (rooms.isNotEmpty() && rooms.none(shows)) null else space.copy(subspaces = visible(space.subspaces, known, shows))
        }

    fun find(spaces: List<Space>, id: String?): Space? =
        if (id == null) null else spaces.firstNotNullOfOrNull { s -> if (s.id == id) s else find(s.subspaces, id) }

    /** The space [id] is directly inside; null for a top-level one. */
    fun parentOf(spaces: List<Space>, id: String): Space? = spaces.firstOrNull { s -> s.subspaces.any { it.id == id } }

    /** The chats in [space]; null keeps everything. A linked person is in it if any of their chats is. */
    fun filter(items: List<ChatListItem>, space: Space?): List<ChatListItem> =
        if (space == null) items else items.filter { it.isIn(space) }

    private fun ChatListItem.isIn(space: Space) = rooms.any { it.roomId in space.allRoomIds }

    /** Whether [item] itself is directly in [space], rather than in a sub-space. */
    fun holds(space: Space, item: ChatListItem): Boolean = item.rooms.any { it.roomId in space.roomIds }

    /** How many of [items] in [space] are unread, leaving muted ones out unless they mention you. */
    fun unread(items: List<ChatListItem>, space: Space): Int = items.count { item ->
        item.isIn(space) && (item.unreadMentions > 0 || (item.hasUnread && !item.rooms.all { it.isMuted }))
    }
}
