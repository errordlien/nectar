package app.nectar.desktop.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.search.ContactSearch
import app.nectar.core.matrix.search.MessageHit
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.search.SearchQuery
import app.nectar.core.matrix.swarm.SwarmAccess
import app.nectar.core.matrix.swarm.SwarmHit
import app.nectar.core.matrix.swarm.SwarmSearch
import app.nectar.desktop.DesktopPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** Chats shown before "Show all", so messages aren't pushed out of view. */
private const val FEW_CHATS = 5

/** The same for what's found in Swarm. */
private const val FEW_SWARM = 3

/**
 * What the chat list shows while you search, as on Android: chats and people
 * whose name (or number, or email) matches, then messages with the words.
 */
@Composable
internal fun SearchResults(
    model: ChatListModel,
    /** Chats whose name matched, already narrowed by the filter and network. */
    chats: List<ChatListItem>,
    chatRoomIds: Set<String>,
    contacts: ContactsState,
    session: MatrixSession,
    selectedKey: String?,
    openMessage: MessageTarget?,
    onSelect: (ChatListItem) -> Unit,
    onOpenPerson: (Person) -> Unit,
    onOpenMessage: (MessageTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val query = model.query
    val filter = model.filter
    val network = model.network
    val messages by session.search.state.collectAsState()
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
    val swarm by session.swarm.state.collectAsState()
    val swarmFits = filter == RoomFilter.All && network == null && SearchQuery.isSearchable(query)
    LaunchedEffect(query) { if (swarmFits) session.swarm.refresh() }
    val swarmHits by produceState(emptyList<SwarmHit>(), swarm.items, query, swarmFits) {
        value = if (swarmFits) withContext(Dispatchers.Default) { SwarmSearch.find(swarm.items, query) } else emptyList()
    }
    var allSwarm by remember(query) { mutableStateOf(false) }
    var reading by remember { mutableStateOf<SwarmHit?>(null) }
    var unlocking by remember { mutableStateOf(false) }
    reading?.let { SwarmReaderDialog(it, query) { reading = null } }
    if (unlocking) SwarmUnlockDialog(session.swarm) { unlocking = false }
    var offerSwarm by remember { mutableStateOf(DesktopPrefs.offerSwarmSearch) }
    var showAll by remember(query) { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(query) { listState.scrollToItem(0) }
    LaunchedEffect(listState, messages.searching, messages.hits.size) {
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 8
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) session.search.loadMore() }
    }

    Box(modifier) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 8.dp)) {
            if (chats.isNotEmpty() || people.isNotEmpty()) {
                item(key = "chats") { SectionTitle("Chats and contacts") }
                val shownChats = if (showAll) chats else chats.take(FEW_CHATS)
                val shownPeople = if (showAll) people else people.take(FEW_CHATS - shownChats.size)
                items(shownChats, key = { it.key }) { item ->
                    ChatRow(
                        item,
                        session,
                        selected = item.key == selectedKey && openMessage == null,
                        showNetworks = network == null,
                        onClick = { onSelect(item) },
                    )
                }
                items(shownPeople, key = { "contact:${it.key}" }) { person ->
                    ResultRow(
                        session,
                        name = person.name,
                        avatarUrl = person.avatarUrl,
                        networks = person.networks,
                        time = null,
                        line = AnnotatedString(person.networks.joinToString(" · ") { it.label }),
                        selected = false,
                        onClick = { onOpenPerson(person) },
                    )
                }
                val total = chats.size + people.size
                if (total > shownChats.size + shownPeople.size) {
                    item(key = "all") {
                        TextButton(onClick = { showAll = true }, modifier = Modifier.padding(horizontal = 6.dp)) { Text("Show all $total") }
                    }
                }
            }
            if (swarmHits.isNotEmpty()) {
                item(key = "swarm") { SectionTitle("Swarm") }
                items(if (allSwarm) swarmHits else swarmHits.take(FEW_SWARM), key = { "swarm:${it.item.key}" }) { hit ->
                    SwarmHitRow(hit, query, onClick = { reading = hit })
                }
                if (!allSwarm && swarmHits.size > FEW_SWARM) {
                    item(key = "swarm-all") {
                        TextButton(onClick = { allSwarm = true }, modifier = Modifier.padding(horizontal = 6.dp)) { Text("Show all ${swarmHits.size}") }
                    }
                }
            }
            if (swarmFits && swarm.problem != null && swarm.access == SwarmAccess.Open) {
                item(key = "swarm-problem") { Hint("${swarm.problem} Showing what's on this PC.") }
            }
            if (swarmFits && swarm.access == SwarmAccess.Locked && offerSwarm) {
                item(key = "swarm-offer") { SwarmOffer(onSetUp = { unlocking = true }, onDismiss = { DesktopPrefs.offerSwarmSearch = false; offerSwarm = false }) }
            }
            if (searchable) {
                item(key = "messages") { SectionTitle("Messages") }
                items(hits, key = { "message:${it.eventId}" }) { hit ->
                    val person = contacts.personForRoom(hit.room.roomId)
                    ResultRow(
                        session,
                        name = person?.name ?: hit.room.name,
                        avatarUrl = person?.avatarUrl ?: hit.room.avatarUrl,
                        networks = listOf(hit.network(contacts, session.userId)),
                        time = formatListTimestamp(hit.timestampMillis),
                        line = hitLine(hit, messages.query, inGroup = person == null && !hit.room.isDirect),
                        selected = openMessage?.eventId == hit.eventId,
                        onClick = { onOpenMessage(hit.target) },
                    )
                }
                item(key = "status") {
                    when {
                        busy -> Hint("Searching messages…")
                        messages.failed -> Hint("Couldn't search all your messages. Check your connection.")
                        hits.isEmpty() && messages.endReached -> Hint("No messages found.")
                    }
                }
                if (messages.indexing) {
                    item(key = "indexing") { Hint("Nectar is still going through your older messages, so some may be missing.") }
                }
            } else if (chats.isEmpty() && people.isEmpty()) {
                item(key = "none") { Hint("No chats match \"$query\".") }
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
        )
    }
}

/** The message's text around the match, with the matching words picked out. */
@Composable
private fun hitLine(hit: MessageHit, query: String, inGroup: Boolean): AnnotatedString {
    val match = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    return remember(hit, query, inGroup, match) {
        val sender = when {
            hit.isOwn -> "You: "
            inGroup -> "${hit.senderName ?: hit.senderId}: "
            else -> ""
        }
        val snippet = SearchQuery.snippet(hit.text, query)
        buildAnnotatedString {
            append(sender)
            append(snippet)
            SearchQuery.highlights(snippet, query).forEach { addStyle(match, sender.length + it.first, sender.length + it.last + 1) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun ResultRow(
    session: MatrixSession,
    name: String,
    avatarUrl: String?,
    networks: List<Network>,
    time: String?,
    line: AnnotatedString,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(name, avatarUrl, session.media, size = 42.dp)
            networks.filter { it != Network.Matrix }.distinct().take(3).forEachIndexed { i, n ->
                NetworkIcon(n, size = 16.dp, modifier = Modifier.align(Alignment.BottomEnd).offset(x = 3.dp - (i * 11).dp, y = 3.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                time?.let {
                    Spacer(Modifier.width(6.dp))
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
