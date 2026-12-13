package app.nectar.ui.rooms

import androidx.compose.foundation.clickable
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
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.ui.formatListTimestamp
import app.nectar.ui.media.Avatar
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomListScreen(
    account: AppState.LoggedIn,
    rooms: RoomListRepository,
    scheduledCount: Int,
    onOpenRoom: (roomId: String) -> Unit,
    onOpenScheduled: () -> Unit,
    onLogout: () -> Unit,
) {
    val state by rooms.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(RoomFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(filter, query) { rooms.setFilter(filter, query) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Chats") },
                actions = {
                    TextButton(onClick = onOpenScheduled) {
                        Text(if (scheduledCount > 0) "🕒 $scheduledCount" else "🕒")
                    }
                    AccountMenu(account, onLogout)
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
                else -> RoomList(state.rooms, onOpenRoom, onNearEnd = rooms::loadMore)
            }
        }
    }
}

@Composable
private fun RoomList(rooms: List<RoomSummary>, onOpenRoom: (String) -> Unit, onNearEnd: () -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState, rooms.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= rooms.size - 10) onNearEnd() }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(rooms, key = { it.roomId }) { room ->
            RoomRow(room, onClick = { onOpenRoom(room.roomId) })
            HorizontalDivider(Modifier.padding(start = 80.dp))
        }
    }
}

@Composable
private fun RoomRow(room: RoomSummary, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(room.name, room.avatarUrl)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    room.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (room.hasUnread) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                room.lastMessageTimestampMillis?.let {
                    Text(
                        formatListTimestamp(it),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (room.hasUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
                    room.unreadMentions > 0 -> Badge { Text("@") }
                    room.unreadMessages > 0 -> Badge { Text(room.unreadMessages.coerceAtMost(99).toString()) }
                    room.isMarkedUnread -> Badge()
                }
            }
        }
    }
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
private fun AccountMenu(account: AppState.LoggedIn, onLogout: () -> Unit) {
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
