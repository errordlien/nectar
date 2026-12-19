package app.nectar.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ChatListOrdering
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.RoomFilter
import org.matrix.rustcomponents.sdk.SyncServiceState

@Composable
fun ChatListPane(
    state: AppState.LoggedIn,
    session: MatrixSession,
    selectedKey: String?,
    onSelect: (ChatListItem) -> Unit,
    onShowScheduled: () -> Unit,
    onEnterRecoveryKey: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rooms by session.rooms.state.collectAsState()
    val contacts by session.contacts.state.collectAsState()
    var filter by remember { mutableStateOf(RoomFilter.All) }
    var query by remember { mutableStateOf("") }
    var network by remember { mutableStateOf<Network?>(null) }

    LaunchedEffect(filter, query) { session.rooms.setFilter(filter, query) }

    val grouped = remember(rooms, contacts) { ChatListGrouping.group(rooms.rooms, contacts) }
    val networks = remember(grouped) { ChatListOrdering.availableNetworks(grouped, session.userId) }
    val items = remember(grouped, network) { ChatListOrdering.filter(grouped, network, session.userId) }

    Column(modifier) {
        Header(state, onShowScheduled, onEnterRecoveryKey, onSignOut)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search chats") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RoomFilter.entries.forEach { f ->
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.name) })
            }
        }
        if (networks.size > 1) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = network == null, onClick = { network = null }, label = { Text("All networks") })
                networks.forEach { n ->
                    FilterChip(selected = network == n, onClick = { network = n }, label = { Text(n.label) })
                }
            }
        }
        val listState = rememberLazyListState()
        // The SDK pages the room list; ask for more near the bottom.
        LaunchedEffect(listState, items.size) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last -> if (last >= items.size - 10) session.rooms.loadMore() }
        }
        if (!rooms.loaded) {
            Text(
                "Loading chats…",
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(items, key = { it.key }) { item ->
                ChatRow(item, session, selected = item.key == selectedKey, onClick = { onSelect(item) })
            }
        }
    }
}

@Composable
private fun Header(
    state: AppState.LoggedIn,
    onShowScheduled: () -> Unit,
    onEnterRecoveryKey: () -> Unit,
    onSignOut: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Chats", style = MaterialTheme.typography.titleLarge)
            Text(
                syncLabel(state.syncState, state.userId),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        var menu by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Scheduled messages") }, onClick = { menu = false; onShowScheduled() })
                DropdownMenuItem(text = { Text("Enter recovery key") }, onClick = { menu = false; onEnterRecoveryKey() })
                DropdownMenuItem(
                    text = { Text(if (state.signingOut) "Signing out…" else "Sign out") },
                    enabled = !state.signingOut,
                    onClick = { menu = false; onSignOut() },
                )
            }
        }
    }
}

private fun syncLabel(sync: SyncServiceState?, userId: String): String = when (sync) {
    SyncServiceState.OFFLINE -> "Offline, retrying…"
    SyncServiceState.ERROR -> "Sync stopped. Restart Nectar if this stays."
    null, SyncServiceState.IDLE -> "Connecting… $userId"
    else -> userId
}

@Composable
private fun ChatRow(item: ChatListItem, session: MatrixSession, selected: Boolean, onClick: () -> Unit) {
    val room = item.primary
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(item.name, item.avatarUrl, session.media, size = 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val labels = ChatListOrdering.networks(item, session.userId).filter { it != Network.Matrix }
                if (labels.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        labels.joinToString(" · ") { it.label },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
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
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            room.lastMessageTimestampMillis?.let {
                Text(formatListTimestamp(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when {
                item.unreadMentions > 0 -> Badge(containerColor = MaterialTheme.colorScheme.error) { Text("@${item.unreadMentions}") }
                item.unreadMessages > 0 && !room.isMuted -> Badge { Text("${item.unreadMessages}") }
                item.isMarkedUnread -> Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}
