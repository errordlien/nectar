package app.nectar.ui.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.search.ContactSearch
import app.nectar.core.matrix.search.MessageHit
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.search.SearchQuery
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.contacts.networksLabel
import app.nectar.ui.formatListTimestamp
import kotlinx.coroutines.flow.distinctUntilChanged

/** Chats shown before "Show all", so messages aren't pushed off the screen. */
private const val FEW_CHATS = 5

/**
 * What the chat list shows while you search: chats and people whose name (or
 * number, or email) matches, then messages that contain the words.
 */
@Composable
internal fun SearchResults(
    session: MatrixSession,
    query: String,
    filter: RoomFilter,
    network: Network?,
    /** Chats whose name matched, already narrowed to [filter] and [network]. */
    chats: List<ChatListItem>,
    chatRoomIds: Set<String>,
    contacts: ContactsState,
    listState: LazyListState,
    onOpen: (ChatListItem) -> Unit,
    onLongPress: (ChatListItem) -> Unit,
    onAccept: (RoomSummary) -> Unit,
    onDecline: (RoomSummary) -> Unit,
    onOpenRoom: (roomId: String) -> Unit,
    onOpenMessage: (MessageTarget) -> Unit,
) {
    val messages by session.search.state.collectAsStateWithLifecycle()
    val people = remember(contacts, query, chatRoomIds, filter, network) {
        if (filter != RoomFilter.All && filter != RoomFilter.People) return@remember emptyList()
        ContactSearch.others(contacts, query, chatRoomIds).filter { network == null || network in it.networks }
    }
    val hits = remember(messages.hits, filter, network, contacts) {
        messages.hits.filter { it.fits(filter, network, contacts, session.userId) }
    }
    val searchable = SearchQuery.isSearchable(query) && filter != RoomFilter.Invites
    // The state trails what's typed; until it catches up, "nothing found" isn't known yet.
    val busy = messages.searching || messages.query != query.trim()
    var showAll by rememberSaveable(query) { mutableStateOf(false) }

    LaunchedEffect(listState, messages.searching, messages.hits.size) {
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 8
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) session.search.loadMore() }
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        if (chats.isNotEmpty() || people.isNotEmpty()) {
            item(key = "chats") { SectionTitle("Chats and contacts") }
            val shownChats = if (showAll) chats else chats.take(FEW_CHATS)
            val shownPeople = if (showAll) people else people.take(FEW_CHATS - shownChats.size)
            items(shownChats, key = { it.key }) { item ->
                if (item.primary.isInvite) {
                    InviteRow(item.primary, session.userId, onAccept = { onAccept(item.primary) }, onDecline = { onDecline(item.primary) })
                } else {
                    RoomRow(item, session.userId, onClick = { onOpen(item) }, onLongClick = { onLongPress(item) })
                }
            }
            items(shownPeople, key = { "contact:${it.key}" }) { person ->
                PersonRow(person, onClick = { onOpenRoom(person.roomIds.first()) })
            }
            val total = chats.size + people.size
            if (total > shownChats.size + shownPeople.size) {
                item(key = "all") {
                    TextButton(onClick = { showAll = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Show all $total") }
                }
            }
        }
        if (searchable) {
            item(key = "messages") { SectionTitle("Messages") }
            items(hits, key = { "message:${it.eventId}" }) { hit ->
                MessageHitRow(hit, messages.query, contacts, session.userId, onClick = { onOpenMessage(hit.target) })
            }
            item(key = "status") {
                when {
                    busy -> Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
                    messages.failed -> StatusLine("Couldn't search all your messages. Check your connection.")
                    hits.isEmpty() && messages.endReached -> StatusLine("No messages found")
                }
            }
            if (messages.indexing) {
                item(key = "indexing") { StatusLine("Nectar is still going through your older messages, so some may be missing.") }
            }
        } else if (chats.isEmpty() && people.isEmpty()) {
            item(key = "none") { StatusLine("No chats match") }
        }
        // Room for the FAB.
        item { Spacer(Modifier.size(88.dp)) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun StatusLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** Someone found by another name, a number or an email rather than their chat's name. */
@Composable
private fun PersonRow(person: Person, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(person.name, person.avatarUrl, person.networks)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                person.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                networksLabel(person.networks),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MessageHitRow(hit: MessageHit, query: String, contacts: ContactsState, ownUserId: String, onClick: () -> Unit) {
    val person = contacts.personForRoom(hit.room.roomId)
    val name = person?.name ?: hit.room.name
    val match = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    val line = remember(hit, query, person, match) {
        val sender = when {
            hit.isOwn -> "You: "
            person != null || hit.room.isDirect -> ""
            else -> "${hit.senderName ?: hit.senderId}: "
        }
        val snippet = SearchQuery.snippet(hit.text, query)
        buildAnnotatedString {
            append(sender)
            append(snippet)
            SearchQuery.highlights(snippet, query).forEach { addStyle(match, sender.length + it.first, sender.length + it.last + 1) }
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(name, person?.avatarUrl ?: hit.room.avatarUrl, listOf(hit.network(contacts, ownUserId)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatListTimestamp(hit.timestampMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
