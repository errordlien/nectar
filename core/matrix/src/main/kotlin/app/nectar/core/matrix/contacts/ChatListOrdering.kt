package app.nectar.core.matrix.contacts

import java.text.Collator
import java.util.Locale

/** How the chat list is ordered. [Recent] is the SDK's own order. */
enum class ChatListSort(
    val label: String,
    /** What it's called in synced settings, so it can't change. */
    val id: String,
) {
    Recent("Recent", "recent"),
    Unread("Unread first", "unread"),
    NameAscending("Name A–Z", "nameAscending"),
    NameDescending("Name Z–A", "nameDescending"),
    Oldest("Oldest first", "oldest"),
    ;

    /** Every order except [Recent] needs the whole list loaded to be right. */
    val needsAllRooms: Boolean get() = this != Recent
}

/**
 * Sorting and the bridge filter for the chat list. Both run on the grouped
 * rows, after [ChatListGrouping], so a linked person sorts by their name and
 * shows under every network they're on.
 */
object ChatListOrdering {

    /**
     * The networks a row is on: a linked person's networks, else the room's
     * bridge, else [Network.Matrix] for a plain Matrix chat.
     */
    fun networks(item: ChatListItem, ownUserId: String): List<Network> =
        item.person?.networks?.takeIf { it.isNotEmpty() }
            ?: listOf(Network.forRoom(item.primary, ownUserId) ?: Network.Matrix)

    /** Networks that appear in [items], in [Network] order, for the filter menu. */
    fun availableNetworks(items: List<ChatListItem>, ownUserId: String): List<Network> {
        val seen = HashSet<Network>()
        items.forEach { seen += networks(it, ownUserId) }
        return Network.entries.filter { it in seen }
    }

    /** Keeps rows on [network]; null keeps everything. */
    fun filter(items: List<ChatListItem>, network: Network?, ownUserId: String): List<ChatListItem> =
        if (network == null) items else items.filter { network in networks(it, ownUserId) }

    /**
     * Orders [items], which arrive most recent first. Invites stay on top for
     * every order but [ChatListSort.Recent], so they aren't lost in an
     * alphabetical list. Ties keep their recency order.
     */
    fun sort(items: List<ChatListItem>, sort: ChatListSort, locale: Locale = Locale.getDefault()): List<ChatListItem> {
        if (sort == ChatListSort.Recent) return items
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        val byName = Comparator<ChatListItem> { a, b -> collator.compare(sortName(a.name), sortName(b.name)) }
        val invitesFirst = compareByDescending<ChatListItem> { it.primary.isInvite }
        val order: Comparator<ChatListItem> = when (sort) {
            ChatListSort.Recent -> return items
            ChatListSort.Unread -> invitesFirst
                .thenByDescending { it.unreadMentions > 0 }
                .thenByDescending { it.hasUnread }
            ChatListSort.NameAscending -> invitesFirst.then(byName)
            ChatListSort.NameDescending -> invitesFirst.then(byName.reversed())
            ChatListSort.Oldest -> invitesFirst.thenBy { latestActivity(it) ?: Long.MAX_VALUE }
        }
        // sortedWith is stable, so equal rows keep the SDK's recency order.
        return items.sortedWith(order)
    }

    /** Newest message across a row's rooms. */
    private fun latestActivity(item: ChatListItem): Long? =
        item.rooms.mapNotNull { it.lastMessageTimestampMillis }.maxOrNull()

    /**
     * Name to sort on: skips leading emoji, punctuation and "#" so "#general"
     * files under G. Names with no letters or digits at all sort last.
     */
    internal fun sortName(name: String): String {
        val start = name.indexOfFirst { it.isLetterOrDigit() }
        return if (start < 0) "\uFFFF$name" else name.substring(start)
    }
}
