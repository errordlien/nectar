package app.nectar.ui.rooms

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.AppState
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ContactDirectory
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.ui.contacts.NetworkPickerSheet
import app.nectar.ui.contacts.PersonSheet
import app.nectar.ui.contacts.SuggestionsSheet
import app.nectar.ui.contacts.networksLabel
import app.nectar.ui.formatListTimestamp
import app.nectar.ui.media.Avatar
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomListScreen(
    account: AppState.LoggedIn,
    rooms: RoomListRepository,
    contacts: ContactDirectory,
    scheduledCount: Int,
    onOpenRoom: (roomId: String) -> Unit,
    onOpenScheduled: () -> Unit,
    onOpenNotifications: () -> Unit,
    onLogout: () -> Unit,
) {
    val state by rooms.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(RoomFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(filter, query) { rooms.setFilter(filter, query) }
    val people by contacts.state.collectAsStateWithLifecycle()
    val items = remember(state.rooms, people) { ChatListGrouping.group(state.rooms, people) }

    // Sheets: pick a network for a merged person, manage a person, review suggestions.
    var pickingFor by remember { mutableStateOf<String?>(null) }
    var managing by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewing by rememberSaveable { mutableStateOf(false) }

    items.firstOrNull { it.key == pickingFor }?.let { item ->
        NetworkPickerSheet(
            item = item,
            onOpenRoom = {
                pickingFor = null
                onOpenRoom(it)
            },
            onManage = {
                pickingFor = null
                managing = item.person?.key
            },
            onDismiss = { pickingFor = null },
        )
    }
    managing?.let { key ->
        // The key changes when membership does, so follow any of its users.
        val person = people.person(key)
        if (person == null) {
            managing = null
        } else {
            PersonSheet(
                person = person,
                contacts = people,
                onUnmerge = { p, userId ->
                    contacts.unmerge(p, userId)
                    managing = null
                },
                onMerge = { a, b ->
                    contacts.merge(a, b)
                    managing = null
                },
                onDismiss = { managing = null },
            )
        }
    }
    if (reviewing) {
        SuggestionsSheet(
            suggestions = people.suggestions,
            onAccept = contacts::accept,
            onDismissSuggestion = contacts::dismiss,
            onDismiss = { reviewing = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Chats") },
                actions = {
                    TextButton(onClick = onOpenScheduled) {
                        Text(if (scheduledCount > 0) "🕒 $scheduledCount" else "🕒")
                    }
                    AccountMenu(account, onOpenNotifications, onLogout)
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search chats") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RoomFilter.entries.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = if (filter == option) RoomFilter.All else option },
                        label = { Text(option.label) },
                    )
                }
            }
            if (people.suggestions.isNotEmpty()) {
                Card(
                    onClick = { reviewing = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    val n = people.suggestions.size
                    Text(
                        "$n possible duplicate ${if (n == 1) "contact" else "contacts"} across networks. Review",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            when {
                state.rooms.isEmpty() && !state.loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
                state.rooms.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    Text(
                        if (filter == RoomFilter.All && query.isBlank()) "No chats yet." else "No chats match.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                else -> RoomList(
                    items = items,
                    loadedRooms = state.rooms.size,
                    onOpen = { item ->
                        if (item.rooms.size == 1) onOpenRoom(item.primary.roomId) else pickingFor = item.key
                    },
                    onManage = { item -> item.person?.let { managing = it.key } },
                    onNearEnd = rooms::loadMore,
                )
            }
        }
    }
}

@Composable
private fun RoomList(
    items: List<ChatListItem>,
    /** Rooms behind [items]; a page of DMs can fold into existing rows without adding any. */
    loadedRooms: Int,
    onOpen: (ChatListItem) -> Unit,
    onManage: (ChatListItem) -> Unit,
    onNearEnd: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState, items.size, loadedRooms) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= items.size - 10) onNearEnd() }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(items, key = { it.key }) { item ->
            RoomRow(item, onClick = { onOpen(item) }, onLongClick = { onManage(item) })
            HorizontalDivider(Modifier.padding(start = 80.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomRow(item: ChatListItem, onClick: () -> Unit, onLongClick: () -> Unit) {
    val room = item.primary
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = if (item.person != null) onLongClick else null,
                onLongClickLabel = if (item.person != null) "Manage contact" else null,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(item.name, item.avatarUrl)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                room.lastMessageTimestampMillis?.let {
                    Text(
                        formatListTimestamp(it),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.hasUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            networkLine(item)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    previewLine(room),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when {
                    item.unreadMentions > 0 -> Badge { Text("@") }
                    item.unreadMessages > 0 -> Badge { Text(item.unreadMessages.coerceAtMost(99).toString()) }
                    item.isMarkedUnread -> Badge()
                }
            }
        }
    }
}

/**
 * Which networks a DM row covers: "WhatsApp · Signal" for a merged person,
 * just the network for a single bridged chat, nothing for plain Matrix rooms.
 */
private fun networkLine(item: ChatListItem): String? {
    if (item.person == null) return null
    val networks = item.rooms.mapNotNull { item.network(it.roomId) }.distinct()
    if (networks.isEmpty() || networks == listOf(Network.Matrix)) return null
    val label = networksLabel(networks)
    // With several networks, say which one the preview is from.
    val latest = item.network(item.primary.roomId)
    return if (networks.size > 1 && latest != null) "$label, latest on ${latest.label}" else label
}

private fun previewLine(room: RoomSummary): String {
    if (room.isInvite) return "Invitation" + (room.lastMessageSender?.let { " from $it" } ?: "")
    val text = room.lastMessage ?: return ""
    val sender = room.lastMessageSender
    // In a DM the sender is obvious unless it's you.
    return if (sender != null && (!room.isDirect || sender == "You")) "$sender: $text" else text
}

private val RoomFilter.label: String
    get() = when (this) {
        RoomFilter.All -> "All"
        RoomFilter.People -> "People"
        RoomFilter.Groups -> "Groups"
        RoomFilter.Unread -> "Unread"
        RoomFilter.Favourites -> "Favourites"
        RoomFilter.Invites -> "Invites"
    }

@Composable
private fun AccountMenu(account: AppState.LoggedIn, onOpenNotifications: () -> Unit, onLogout: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text(account.userId, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Sync: ${account.syncState?.name?.lowercase() ?: "starting"}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
                onClick = {},
                enabled = false,
            )
            DropdownMenuItem(
                text = { Text("Notifications") },
                onClick = {
                    open = false
                    onOpenNotifications()
                },
            )
            DropdownMenuItem(
                text = { Text(if (account.signingOut) "Signing out…" else "Sign out") },
                onClick = {
                    open = false
                    onLogout()
                },
                enabled = !account.signingOut,
            )
        }
    }
}
