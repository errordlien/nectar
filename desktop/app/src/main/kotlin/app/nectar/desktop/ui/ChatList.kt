package app.nectar.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ChatListOrdering
import app.nectar.core.matrix.contacts.ChatListSort
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.spaces.Space
import app.nectar.ui.shared.formatListTimestamp
import org.matrix.rustcomponents.sdk.SyncServiceState

/** What the chat list shows: SDK-side filter and search, plus our network and sort. */
@Stable
class ChatListModel {
    var filter by mutableStateOf(RoomFilter.All)
    var query by mutableStateOf("")
    var sort by mutableStateOf(ChatListSort.Recent)

    /** Picked on the network rail; null means every network. */
    var network by mutableStateOf<Network?>(null)
        private set

    /** The space picked on the rail, by id. Picking one shows its chats on every network, so [network] is null then. */
    var space by mutableStateOf<String?>(null)
        private set

    /** Lists every chat, whatever [filter] and [query] say, while a dialog needs them all. */
    var everyChat by mutableStateOf(false)

    fun pick(network: Network?) {
        this.network = network
        space = null
    }

    fun pickSpace(id: String) {
        network = null
        space = id
    }

    val searchFocus = FocusRequester()
}

val RoomFilter.label: String
    get() = when (this) {
        RoomFilter.All -> "All chats"
        RoomFilter.People -> "People"
        RoomFilter.Groups -> "Groups"
        RoomFilter.Unread -> "Unread"
        RoomFilter.Favourites -> "Favourites"
        RoomFilter.Invites -> "Invites"
    }

/**
 * The middle column: the picked network's name, search, a filter/sort
 * dropdown and the chats. Everything fits the column's width; nothing
 * scrolls sideways.
 */
@Composable
fun ChatListPane(
    model: ChatListModel,
    items: List<ChatListItem>,
    loaded: Boolean,
    syncState: SyncServiceState?,
    userId: String,
    session: MatrixSession,
    selectedKey: String?,
    listState: LazyListState,
    onSelect: (ChatListItem) -> Unit,
    /** The open space, if one is picked. */
    space: Space?,
    onSpaceSettings: (Space) -> Unit,
    onChatSpaces: (ChatListItem) -> Unit,
    contacts: ContactsState,
    /** Every chat whose name the search matched, before the network rail narrows them. */
    chatRoomIds: Set<String>,
    /** The found message that's open, to mark it in the results. */
    openMessage: MessageTarget?,
    onOpenPerson: (Person) -> Unit,
    onOpenMessage: (MessageTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    space?.name ?: model.network?.label ?: "All networks",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    syncLabel(syncState, userId),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (space != null) {
                IconButton(onClick = { onSpaceSettings(space) }) {
                    Icon(Icons.Default.Tune, contentDescription = "Chats in ${space.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FilterMenu(model)
        }
        OutlinedTextField(
            value = model.query,
            onValueChange = { model.query = it },
            placeholder = { Text("Search chats and messages", maxLines = 1) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (model.query.isNotEmpty()) {
                    IconButton(onClick = { model.query = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear search") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).focusRequester(model.searchFocus),
        )
        ActiveFilterLine(model)

        if (model.query.isNotBlank()) {
            SearchResults(
                model = model,
                chats = items,
                chatRoomIds = chatRoomIds,
                contacts = contacts,
                session = session,
                selectedKey = selectedKey,
                openMessage = openMessage,
                onSelect = onSelect,
                onOpenPerson = onOpenPerson,
                onOpenMessage = onOpenMessage,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            return@Column
        }

        // The SDK pages the room list; ask for more near the bottom.
        LaunchedEffect(listState, items.size) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last -> if (last >= items.size - 10) session.rooms.loadMore() }
        }
        when {
            !loaded -> Hint("Loading chats…")
            items.isEmpty() && space != null && space.canEdit && model.filter == RoomFilter.All ->
                Hint("No chats in this space yet. Add some with the button next to its name.")
            items.isEmpty() -> Hint("Nothing here.")
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 8.dp)) {
                items(items, key = { it.key }) { item ->
                    ContextMenuArea(items = { if (item.primary.isInvite) emptyList() else listOf(ContextMenuItem("Spaces…") { onChatSpaces(item) }) }) {
                        ChatRow(item, session, selected = item.key == selectedKey, showNetworks = model.network == null, onClick = { onSelect(item) })
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        modifier = Modifier.padding(16.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** Funnel button: one dropdown for the chat-type filter and the sort order. */
@Composable
private fun FilterMenu(model: ChatListModel) {
    var open by remember { mutableStateOf(false) }
    val active = model.filter != RoomFilter.All || model.sort != ChatListSort.Recent
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Default.FilterList,
                contentDescription = "Filter and sort",
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MenuHeading("Show")
            RoomFilter.entries.forEach { f ->
                CheckItem(f.label, checked = model.filter == f) { model.filter = f; open = false }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            MenuHeading("Sort by")
            ChatListSort.entries.forEach { s ->
                CheckItem(s.label, checked = model.sort == s) { model.sort = s; open = false }
            }
        }
    }
}

@Composable
private fun MenuHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun CheckItem(text: String, checked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        onClick = onClick,
        leadingIcon = {
            if (checked) Icon(Icons.Default.Check, contentDescription = null) else Spacer(Modifier.size(24.dp))
        },
    )
}

/** "Unread · Name A–Z  ✕" under the search box, so a forgotten filter is visible. */
@Composable
private fun ActiveFilterLine(model: ChatListModel) {
    val parts = buildList {
        if (model.filter != RoomFilter.All) add(model.filter.label)
        if (model.sort != ChatListSort.Recent) add(model.sort.label)
    }
    if (parts.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            parts.joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            "Reset",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                model.filter = RoomFilter.All
                model.sort = ChatListSort.Recent
            }.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun syncLabel(sync: SyncServiceState?, userId: String): String = when (sync) {
    SyncServiceState.OFFLINE -> "Offline, retrying…"
    SyncServiceState.ERROR -> "Sync stopped. Restart Nectar if this stays."
    null, SyncServiceState.IDLE -> "Connecting… $userId"
    else -> userId
}

@Composable
internal fun ChatRow(item: ChatListItem, session: MatrixSession, selected: Boolean, showNetworks: Boolean, onClick: () -> Unit) {
    val room = item.primary
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(item.name, item.avatarUrl, session.media, size = 42.dp)
            if (showNetworks) {
                // Logos on the avatar's corner, Beeper-style, instead of words that ran off the row.
                val shown = ChatListOrdering.networks(item, session.userId).filter { it != Network.Matrix }.distinct().take(3)
                shown.forEachIndexed { i, n ->
                    NetworkIcon(
                        n,
                        size = 16.dp,
                        modifier = Modifier.align(Alignment.BottomEnd).offset(x = 3.dp - (i * 11).dp, y = 3.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                room.lastMessageTimestampMillis?.let {
                    Spacer(Modifier.width(6.dp))
                    Text(formatListTimestamp(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val preview = when {
                    room.isInvite -> "Invitation"
                    room.lastMessage == null -> ""
                    room.lastMessageSender != null && !room.isOneToOne -> "${room.lastMessageSender}: ${room.lastMessage}"
                    else -> room.lastMessage
                }
                Text(
                    preview.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when {
                    item.unreadMentions > 0 -> Badge(containerColor = MaterialTheme.colorScheme.error) { Text("@${item.unreadMentions}") }
                    item.unreadMessages > 0 && !room.isMuted -> Badge { Text(countLabel(item.unreadMessages)) }
                    item.isMarkedUnread -> Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
            }
        }
    }
}

fun countLabel(n: Int): String = if (n > 99) "99+" else n.toString()
