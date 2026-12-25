package app.nectar.ui.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.search.ContactSearch
import app.nectar.share.DirectShare
import app.nectar.share.IncomingShare
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.readableWidth
import app.nectar.ui.contacts.networksLabel
import app.nectar.ui.rooms.itemNetworks
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * "Send to…": where something shared from another app goes. The people you
 * share with most sit in a row on top (like WhatsApp's frequent contacts),
 * then every chat, searchable. Picking one opens that chat with the text in
 * the composer and any files ready to send.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(
    session: MatrixSession,
    share: IncomingShare,
    mergeContacts: Boolean,
    onPick: (roomId: String) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val rooms = session.rooms
    val state by rooms.state.collectAsStateWithLifecycle()
    val people by session.contacts.state.collectAsStateWithLifecycle()
    val favouriteRooms by rooms.favourites.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    // The chat list's own filter may be narrowed; here we want every chat.
    LaunchedEffect(query) { rooms.setFilter(RoomFilter.All, query) }
    // Don't leave the search applied; the chat list sets its own filter again when it shows.
    DisposableEffect(rooms) { onDispose { rooms.setFilter(RoomFilter.All, "") } }

    // The list only searches room names; people also match by the name you gave them, or their number.
    val byContact by produceState(emptyList<RoomSummary>(), state.rooms, people, query) {
        val ids = if (mergeContacts) {
            ContactSearch.others(people, query, state.rooms.mapTo(HashSet()) { it.roomId }).flatMap { it.roomIds }
        } else {
            emptyList()
        }
        value = if (ids.isEmpty()) emptyList() else rooms.summaries(ids).sortedByDescending { it.lastMessageTimestampMillis ?: 0 }
    }
    val grouped = remember(state.rooms, byContact, people, mergeContacts) {
        // The list may have caught up with some of these already.
        val listed = state.rooms.mapTo(HashSet()) { it.roomId }
        ChatListGrouping.group(state.rooms + byContact.filter { it.roomId !in listed }, people, mergeContacts)
            .filterNot { it.primary.isInvite }
    }
    val frequent = remember(state.rooms, favouriteRooms, people, mergeContacts) {
        DirectShare.suggestions(context, DirectShare.items(session, mergeContacts))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, "Cancel") } },
                title = { Text(if (share.isForward) "Forward to…" else "Send to…") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            SharePreview(share)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search chats") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Clear search") } }
                } else {
                    null
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            val listState = rememberLazyListState()
            LaunchedEffect(listState, grouped.size) {
                snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                    .distinctUntilChanged()
                    .collect { last -> if (last >= grouped.size - 10) rooms.loadMore() }
            }
            if (grouped.isEmpty() && !state.loaded) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                return@Column
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                if (query.isBlank() && frequent.isNotEmpty()) {
                    item(key = "frequent-header") { SectionHeader("Frequent") }
                    item(key = "frequent") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(frequent, key = { it.item.key }) { s ->
                                FrequentTarget(s.item, session.userId, onClick = { onPick(s.roomId) })
                            }
                        }
                    }
                    item(key = "all-header") { SectionHeader("Recent chats") }
                }
                if (grouped.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "No chats match",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
                items(grouped, key = { it.key }) { item ->
                    TargetRow(item, session.userId, onClick = { onPick(item.primary.roomId) })
                }
            }
        }
    }
}

/** What's being shared: the text (first lines) and/or how many files. */
@Composable
private fun SharePreview(share: IncomingShare) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (share.hasFiles) {
                Text(
                    "${if (share.isForward) "Forwarding" else "Sharing"} ${share.describeFiles()}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            share.text?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FrequentTarget(item: ChatListItem, ownUserId: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(76.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BadgedAvatar(item.name, item.avatarUrl, itemNetworks(item, ownUserId), size = 56.dp)
        Spacer(Modifier.size(4.dp))
        Text(
            item.name.substringBefore(' ').ifBlank { item.name },
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TargetRow(item: ChatListItem, ownUserId: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val networks = itemNetworks(item, ownUserId)
        BadgedAvatar(item.name, item.avatarUrl, networks, size = 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val label = networksLabel(networks)
            if (label.isNotBlank()) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
