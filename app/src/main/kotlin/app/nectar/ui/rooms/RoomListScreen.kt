package app.nectar.ui.rooms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.NectarApplication
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ChatListOrdering
import app.nectar.core.matrix.contacts.ChatListSort
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.NotificationLevel
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.profiles.ProfileEntry
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.spaces.SpaceTree
import app.nectar.push.LowPriorityRooms
import app.nectar.push.PushStatus
import app.nectar.shortcuts.ChatShortcuts
import app.nectar.ui.components.ActionRunner
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.ScrollingSheet
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.readableWidth
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.contacts.PersonSheet
import app.nectar.ui.contacts.RenamePersonDialog
import app.nectar.ui.contacts.SuggestionsSheet
import app.nectar.ui.contacts.networksLabel
import app.nectar.ui.media.Avatar
import app.nectar.ui.profiles.ProfileDot
import app.nectar.ui.shared.formatListTimestamp
import app.nectar.ui.spaces.ChatSpacesSheet
import app.nectar.ui.spaces.SpaceChip
import app.nectar.ui.spaces.SpaceNameDialog
import app.nectar.ui.spaces.SpacesSheet
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The inbox: every chat, people merged across bridges, with network badges,
 * filters, invites you can accept inline, and a long-press menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomListScreen(
    session: MatrixSession,
    mergeContacts: Boolean,
    sort: ChatListSort,
    onSortChange: (ChatListSort) -> Unit,
    onOpenRoom: (roomId: String) -> Unit,
    onOpenMessage: (MessageTarget) -> Unit,
    onOpenDetails: (roomId: String) -> Unit,
    onOpenSpace: (spaceId: String) -> Unit,
    onStartChat: () -> Unit,
    /** The profile on screen, when there are several to tell apart. */
    profile: ProfileEntry?,
    onOpenProfiles: () -> Unit,
    onOpenNotifications: () -> Unit,
) {
    val pushStatus by (LocalContext.current.applicationContext as NectarApplication)
        .pushManager.status.collectAsStateWithLifecycle()
    val rooms = session.rooms
    val contacts = session.contacts
    val state by rooms.state.collectAsStateWithLifecycle()
    val account by session.account.profile.collectAsStateWithLifecycle()
    // Favourites have their own row now, so an old saved "Favourites" filter falls back to All.
    var filter by rememberSaveable { mutableStateOf(RoomFilter.All) }
    if (filter == RoomFilter.Favourites) filter = RoomFilter.All
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(filter, query) { rooms.setFilter(filter, query) }
    LaunchedEffect(session, query) { session.search.setQuery(query) }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    var searchFocused by remember { mutableStateOf(false) }
    val searching = searchFocused || query.isNotBlank()
    /** Bridge filter, separate from [filter]: null is every network. Not kept across restarts. */
    var bridgeName by rememberSaveable { mutableStateOf<String?>(null) }
    val bridge = bridgeName?.let { name -> Network.entries.firstOrNull { it.name == name } }
    /** The space the list shows; null for every chat. Not kept across restarts, like the network. */
    var spaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSpaces by rememberSaveable { mutableStateOf(false) }
    val spaces by session.spaces.state.collectAsStateWithLifecycle()
    val spaceInvites by rooms.spaceInvites.collectAsStateWithLifecycle()
    val space = SpaceTree.find(spaces.spaces, spaceId)
    // Left, here or on another device.
    LaunchedEffect(spaces, spaceId) { if (spaces.loaded && space == null) spaceId = null }
    // Our own sorting and the bridge filter need every room, not just the first page.
    // So does search: contacts come from the chats that have loaded.
    LaunchedEffect(sort, bridge, searching, spaceId, showSpaces) {
        rooms.setLoadAll(sort.needsAllRooms || bridge != null || searching || spaceId != null || showSpaces)
    }
    val people by contacts.state.collectAsStateWithLifecycle()
    val favouriteRooms by rooms.favourites.collectAsStateWithLifecycle()
    // A search looks everywhere, whichever space is open.
    val inSpace = space.takeIf { query.isBlank() }
    val favourites = remember(favouriteRooms, people, mergeContacts, bridge, inSpace) {
        ChatListOrdering.filter(SpaceTree.filter(ChatListGrouping.group(favouriteRooms, people, mergeContacts), inSpace), bridge, session.userId)
    }
    // While not searching, favourites live in the row above the filters instead of the list.
    val showFavouritesRow = query.isBlank() && favourites.isNotEmpty()
    val everything = remember(state.rooms, people, mergeContacts) {
        ChatListGrouping.group(state.rooms, people, mergeContacts)
    }
    val grouped = remember(everything, inSpace) { SpaceTree.filter(everything, inSpace) }
    val bridgeOptions = remember(grouped, bridge) {
        val found = ChatListOrdering.availableNetworks(grouped, session.userId)
        // Keep the current pick listed even if a narrower filter hid its chats.
        if (bridge != null && bridge !in found) found + bridge else found
    }
    val items = remember(grouped, showFavouritesRow, bridge, sort) {
        val visible = if (showFavouritesRow) grouped.filterNot { item -> item.rooms.any { it.isFavourite } } else grouped
        ChatListOrdering.sort(ChatListOrdering.filter(visible, bridge, session.userId), sort)
    }
    // A linked contact opens as one chat that merges all their networks.
    val openItem: (ChatListItem) -> Unit = { item -> onOpenRoom(item.primary.roomId) }
    val runner = rememberActionRunner()

    var managing by rememberSaveable { mutableStateOf<String?>(null) }
    /** Open [managing] straight on the "Link with…" picker. */
    var linking by rememberSaveable { mutableStateOf(false) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    /** The [Person.key] being renamed. */
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var actionsFor by remember { mutableStateOf<ChatListItem?>(null) }
    var spacesFor by remember { mutableStateOf<ChatListItem?>(null) }
    /** Naming a new space, with this chat in it if given. */
    var newSpace by remember { mutableStateOf<NewSpace?>(null) }
    var confirmLeave by remember { mutableStateOf<RoomSummary?>(null) }

    managing?.let { key ->
        val person = people.person(key)
        if (person == null) {
            managing = null
        } else {
            PersonSheet(
                person = person,
                contacts = people,
                onUnmerge = { p, userId -> contacts.unmerge(p, userId) },
                onMerge = { a, b ->
                    contacts.merge(a, b)
                    managing = null
                    runner.toast("Linked ${a.name} and ${b.name}")
                },
                onRename = contacts::rename,
                onDismiss = { managing = null },
                startLinking = linking,
            )
        }
    }
    renaming?.let { key ->
        val person = people.person(key)
        if (person == null) {
            renaming = null
        } else {
            RenamePersonDialog(
                person,
                onRename = { runner.run("Couldn't rename") { contacts.rename(person, it) } },
                onDismiss = { renaming = null },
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
    if (showSpaces) {
        SpacesSheet(
            session = session,
            chats = everything,
            selectedId = spaceId,
            runner = runner,
            onPick = {
                showSpaces = false
                spaceId = it?.id
            },
            onManage = {
                showSpaces = false
                onOpenSpace(it.id)
            },
            onNew = {
                showSpaces = false
                newSpace = NewSpace(null)
            },
            onDismiss = { showSpaces = false },
        )
    }
    spacesFor?.let { item ->
        ChatSpacesSheet(
            item = item,
            session = session,
            runner = runner,
            onNew = {
                spacesFor = null
                newSpace = NewSpace(item)
            },
            onDismiss = { spacesFor = null },
        )
    }
    newSpace?.let { new ->
        SpaceNameDialog(
            title = "New space",
            confirm = "Create",
            onSave = { name ->
                val id = session.spaces.create(name)
                if (new.chat == null) {
                    onOpenSpace(id)
                } else if (session.spaces.awaitSpace(id) != null) {
                    session.spaces.setHolds(id, new.chat, inside = true)
                }
            },
            onDismiss = { newSpace = null },
            runner = runner,
        )
    }
    actionsFor?.let { item ->
        ChatActionsSheet(
            item = item,
            session = session,
            runner = runner,
            onOpenDetails = { onOpenDetails(item.primary.roomId) },
            onRename = item.person?.let { p -> { renaming = p.key } },
            onLinkContact = item.person?.let { p ->
                {
                    linking = true
                    managing = p.key
                }
            },
            onManageContact = item.person?.takeIf { it.identities.size > 1 }?.let { p ->
                {
                    linking = false
                    managing = p.key
                }
            },
            onSpaces = { spacesFor = item },
            onLeave = { confirmLeave = item.primary },
            onDismiss = { actionsFor = null },
        )
    }
    confirmLeave?.let { room ->
        AlertDialog(
            onDismissRequest = { confirmLeave = null },
            title = { Text(if (room.isDirect) "Leave this chat?" else "Leave ${room.name}?") },
            text = { Text("You'll stop getting messages from it. For a bridged chat this only leaves the Matrix side.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = null
                    runner.run("Couldn't leave") { session.roomController(room.roomId).use { it.leave() } }
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = null }) { Text("Cancel") } },
        )
    }

    val listState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val expandedFab by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onOpenProfiles, modifier = Modifier.semantics { contentDescription = "Switch profile" }) {
                        if (profile != null) ProfileDot(profile.title, profile.profile.color, size = 32.dp) else Avatar(account.name, account.avatarUrl, size = 32.dp)
                    }
                },
                title = { Text(profile?.title ?: "Chats", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onStartChat,
                expanded = expandedFab,
                icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                text = { Text("New chat") },
            )
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    searchListState.requestScrollToItem(0)
                },
                placeholder = { Text("Search chats and messages", maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .onFocusChanged { searchFocused = it.isFocused },
            )
            if (showFavouritesRow) {
                FavouritesRow(
                    favourites = favourites,
                    ownUserId = session.userId,
                    onOpen = openItem,
                    onLongPress = { actionsFor = it },
                )
            }
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SpaceChip(space, spaceInvites.size, onClick = { showSpaces = true })
                SortChip(sort, onSortChange)
                BridgeChip(bridge, bridgeOptions, onPick = { bridgeName = it?.name })
                RoomFilter.entries.filter { it != RoomFilter.All && it != RoomFilter.Favourites }.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = if (filter == option) RoomFilter.All else option },
                        label = { Text(option.label) },
                    )
                }
            }
            pushProblem(pushStatus)?.let { problem ->
                PushBanner(problem, onFix = onOpenNotifications)
            }
            if (people.suggestions.isNotEmpty() && mergeContacts && query.isBlank()) {
                SuggestionsBanner(people.suggestions.size, onReview = { reviewing = true })
            }
            val unfiltered = filter == RoomFilter.All && bridge == null && space == null
            val accept: (RoomSummary) -> Unit = { room ->
                runner.run("Couldn't join", onSuccess = { onOpenRoom(room.roomId) }) {
                    session.roomController(room.roomId).use { it.join() }
                }
            }
            val decline: (RoomSummary) -> Unit = { room ->
                runner.run("Couldn't decline") { session.roomController(room.roomId).use { it.leave() } }
            }
            when {
                query.isNotBlank() -> SearchResults(
                    session = session,
                    query = query,
                    filter = filter,
                    network = bridge,
                    chats = items,
                    // Whichever chats a name matched, before the network filter.
                    chatRoomIds = remember(state.rooms) { state.rooms.mapTo(HashSet()) { it.roomId } },
                    contacts = people,
                    listState = searchListState,
                    onOpen = openItem,
                    onLongPress = { actionsFor = it },
                    onAccept = accept,
                    onDecline = decline,
                    onOpenRoom = onOpenRoom,
                    onOpenMessage = onOpenMessage,
                )
                state.rooms.isEmpty() && !state.loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
                state.rooms.isEmpty() || (items.isEmpty() && !showFavouritesRow) -> EmptyState(
                    when {
                        unfiltered -> "No chats yet"
                        space != null && bridge == null && filter == RoomFilter.All -> "No chats in ${space.name}"
                        bridge != null && filter == RoomFilter.All -> "No ${bridge.label} chats"
                        else -> "No chats match"
                    },
                    when {
                        unfiltered -> "Start one with New chat, or connect a bridge on your server."
                        space != null && bridge == null && filter == RoomFilter.All ->
                            "Long-press a chat and pick Spaces to add it, or open this space's settings from the Spaces button."
                        bridge != null -> "Showing ${bridge.label} only. Pick All networks to see everything."
                        else -> null
                    },
                )
                else -> RoomList(
                    items = items,
                    loadedRooms = state.rooms.size,
                    ownUserId = session.userId,
                    listState = listState,
                    onOpen = openItem,
                    onLongPress = { actionsFor = it },
                    onAccept = accept,
                    onDecline = decline,
                    onNearEnd = rooms::loadMore,
                )
            }
        }
    }
}

/** A space being named, to put [chat] in once it's made. */
private class NewSpace(val chat: ChatListItem?)

/** Why messages won't notify while Nectar is closed, or null if push is fine (or deliberately off). */
private fun pushProblem(status: PushStatus): String? = when (status) {
    PushStatus.NoDistributor -> "Install a push app like ntfy to get messages while Nectar is closed"
    PushStatus.NotChosen -> "Pick a push app to get messages while Nectar is closed"
    is PushStatus.Failed -> "Push isn't working: tap to see why"
    else -> null
}

@Composable
private fun PushBanner(text: String, onFix: () -> Unit) {
    Card(
        onClick = onFix,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.NotificationsOff, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Notifications", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
            TextButton(onClick = onFix) { Text("Fix") }
        }
    }
}

@Composable
private fun SuggestionsBanner(count: Int, onReview: () -> Unit) {
    Card(
        onClick = onReview,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.People, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Link contacts",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    "$count possible ${if (count == 1) "duplicate" else "duplicates"} across your networks",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            TextButton(onClick = onReview) { Text("Review") }
        }
    }
}

@Composable
fun EmptyState(title: String, body: String?) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        body?.let {
            Spacer(Modifier.size(8.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/**
 * Favourite chats as a scrolling row of avatars above the filter chips, like
 * pinned chats in Signal or Beeper. Tap opens, long-press shows chat options.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavouritesRow(
    favourites: List<ChatListItem>,
    ownUserId: String,
    onOpen: (ChatListItem) -> Unit,
    onLongPress: (ChatListItem) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        items(favourites, key = { it.key }) { item ->
            Column(
                Modifier
                    .width(76.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        onClick = { onOpen(item) },
                        onLongClick = { onLongPress(item) },
                        onLongClickLabel = "Chat options",
                    )
                    .padding(vertical = 6.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    BadgedAvatar(item.name, item.avatarUrl, itemNetworks(item, ownUserId), size = 56.dp)
                    val muted = item.rooms.all { it.isMuted }
                    val badge = Modifier.align(Alignment.TopEnd)
                    when {
                        item.unreadMentions > 0 -> Badge(badge, containerColor = MaterialTheme.colorScheme.error) { Text("@") }
                        item.unreadMessages > 0 -> Badge(
                            badge,
                            containerColor = if (muted) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ) { Text(if (item.unreadMessages > 99) "99+" else item.unreadMessages.toString()) }
                        item.isMarkedUnread -> Badge(badge, containerColor = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(Modifier.size(4.dp))
                Text(
                    item.name.substringBefore(' ').ifBlank { item.name },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun RoomList(
    items: List<ChatListItem>,
    loadedRooms: Int,
    ownUserId: String,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onOpen: (ChatListItem) -> Unit,
    onLongPress: (ChatListItem) -> Unit,
    onAccept: (RoomSummary) -> Unit,
    onDecline: (RoomSummary) -> Unit,
    onNearEnd: () -> Unit,
) {
    LaunchedEffect(listState, items.size, loadedRooms) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= items.size - 10) onNearEnd() }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(items, key = { it.key }) { item ->
            if (item.primary.isInvite) {
                InviteRow(item.primary, ownUserId, onAccept = { onAccept(item.primary) }, onDecline = { onDecline(item.primary) })
            } else {
                RoomRow(item, ownUserId, onClick = { onOpen(item) }, onLongClick = { onLongPress(item) })
            }
        }
        // Room for the FAB.
        item { Spacer(Modifier.size(88.dp)) }
    }
}

/** Networks a row covers, for the avatar badges. */
fun itemNetworks(item: ChatListItem, ownUserId: String): List<Network> =
    item.person?.networks?.takeIf { it.isNotEmpty() }
        ?: listOfNotNull(Network.forRoom(item.primary, ownUserId))

/** Picks the chat list order. Highlighted when it isn't the default (Recent). */
@Composable
private fun SortChip(sort: ChatListSort, onChange: (ChatListSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = sort != ChatListSort.Recent,
            onClick = { open = true },
            label = { Text(sort.label) },
            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = "Sort", Modifier.size(18.dp)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ChatListSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        open = false
                        onChange(option)
                    },
                    trailingIcon = if (option == sort) {
                        { Icon(Icons.Filled.Check, contentDescription = "Selected") }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/**
 * Narrows the list to one network, on top of the other filters and in any
 * sort order. Lists only the networks your chats are on.
 */
@Composable
private fun BridgeChip(bridge: Network?, options: List<Network>, onPick: (Network?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = bridge != null,
            onClick = { open = true },
            label = { Text(bridge?.label ?: "All networks") },
            leadingIcon = { Icon(Icons.Outlined.Hub, contentDescription = "Network", Modifier.size(18.dp)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (listOf<Network?>(null) + options).forEach { option ->
                DropdownMenuItem(
                    text = { Text(option?.label ?: "All networks") },
                    onClick = {
                        open = false
                        onPick(option)
                    },
                    trailingIcon = if (option == bridge) {
                        { Icon(Icons.Filled.Check, contentDescription = "Selected") }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RoomRow(item: ChatListItem, ownUserId: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val room = item.primary
    val muted = item.rooms.all { it.isMuted }
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Chat options")
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(item.name, item.avatarUrl, itemNetworks(item, ownUserId))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (item.hasUnread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (room.isFavourite) {
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Filled.Star, "Favourite", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    if (room.isEncrypted && !room.isDirect) {
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Outlined.Lock, "Encrypted", Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.width(8.dp))
                room.lastMessageTimestampMillis?.let {
                    Text(
                        formatListTimestamp(it),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.hasUnread && !muted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    previewLine(item),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (item.hasUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (muted) {
                    Icon(
                        Icons.Outlined.NotificationsOff,
                        "Muted",
                        Modifier.padding(start = 4.dp).size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(4.dp))
                when {
                    item.unreadMentions > 0 -> Badge(containerColor = MaterialTheme.colorScheme.error) { Text("@") }
                    item.unreadMessages > 0 -> Badge(
                        containerColor = if (muted) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) { Text(if (item.unreadMessages > 99) "99+" else item.unreadMessages.toString()) }
                    item.isMarkedUnread -> Badge(containerColor = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
internal fun InviteRow(room: RoomSummary, ownUserId: String, onAccept: () -> Unit, onDecline: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BadgedAvatar(room.name, room.avatarUrl, listOfNotNull(Network.forRoom(room, ownUserId)))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(room.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (room.isDirect) "Wants to chat with you" else "Invited you" + (room.lastMessageSender?.let { " · from $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDecline) { Text("Decline") }
                Button(onClick = onAccept) { Text("Accept") }
            }
        }
    }
}

/** Long-press menu on a chat row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatActionsSheet(
    item: ChatListItem,
    session: MatrixSession,
    runner: ActionRunner,
    onOpenDetails: () -> Unit,
    /** Null when this isn't a one-to-one chat; a group's name is the same for everyone in it. */
    onRename: (() -> Unit)?,
    /** Null when this isn't a one-to-one chat (nobody to link). */
    onLinkContact: (() -> Unit)?,
    /** Null unless this person already has linked accounts. */
    onManageContact: (() -> Unit)?,
    onSpaces: () -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val room = item.primary
    val muted = item.rooms.all { it.isMuted }
    fun act(failure: String, block: suspend (app.nectar.core.matrix.rooms.RoomController) -> Unit) {
        onDismiss()
        runner.run(failure) {
            // A merged person's row covers several rooms: apply to all of them.
            item.rooms.forEach { r -> session.roomController(r.roomId).use { block(it) } }
        }
    }
    ScrollingSheet(onDismiss) {
        Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BadgedAvatar(item.name, item.avatarUrl, itemNetworks(item, session.userId), size = 40.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                item.person?.let {
                    Text(networksLabel(it.networks), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (item.hasUnread) {
            SettingsRow(Icons.Outlined.MarkChatRead, "Mark as read", onClick = { act("Couldn't mark as read") { it.markAsRead() } })
        } else {
            SettingsRow(Icons.Outlined.MarkChatUnread, "Mark as unread", onClick = { act("Couldn't mark as unread") { it.setMarkedUnread(true) } })
        }
        if (room.isFavourite) {
            SettingsRow(Icons.Outlined.StarOutline, "Remove from favourites", onClick = { act("Couldn't update") { it.setFavourite(false) } })
        } else {
            SettingsRow(Icons.Filled.Star, "Add to favourites", onClick = { act("Couldn't update") { it.setFavourite(true) } })
        }
        if (muted) {
            SettingsRow(Icons.Outlined.Notifications, "Unmute", onClick = { act("Couldn't unmute") { it.setNotificationLevel(NotificationLevel.Default) } })
        } else {
            SettingsRow(Icons.Outlined.NotificationsOff, "Mute", onClick = { act("Couldn't mute") { it.setNotificationLevel(NotificationLevel.Mute) } })
        }
        val lowPriority = item.rooms.all { it.isLowPriority }
        val sheetContext = androidx.compose.ui.platform.LocalContext.current
        fun setLowPriority(low: Boolean) {
            item.rooms.forEach { LowPriorityRooms.set(sheetContext, it.roomId, low) }
            act("Couldn't update") { it.setLowPriority(low) }
        }
        if (lowPriority) {
            SettingsRow(
                Icons.Outlined.Notifications,
                "Remove low priority",
                subtitle = "Notifications pop up and make a sound again",
                onClick = { setLowPriority(false) },
            )
        } else {
            SettingsRow(
                Icons.Outlined.NotificationsPaused,
                "Low priority",
                subtitle = if (item.rooms.any { it.isFavourite }) {
                    "Notify silently, in the Silent section. Removes it from favourites"
                } else {
                    "Notify silently, in the Silent section"
                },
                onClick = { setLowPriority(true) },
            )
        }
        if (!room.isInvite) {
            SettingsRow(Icons.Outlined.Workspaces, "Spaces", subtitle = "Group it with other chats", onClick = {
                onDismiss()
                onSpaces()
            })
        }
        if (onRename != null) {
            SettingsRow(
                Icons.Outlined.Edit,
                "Rename",
                subtitle = "Only you see the name",
                onClick = {
                    onDismiss()
                    onRename()
                },
            )
        }
        if (onLinkContact != null) {
            SettingsRow(
                Icons.Outlined.Link,
                "Link contact",
                subtitle = "Same person on another network? Show them as one",
                onClick = {
                    onDismiss()
                    onLinkContact()
                },
            )
        }
        if (onManageContact != null) {
            SettingsRow(
                Icons.Outlined.People,
                "Linked accounts",
                subtitle = "${networksLabel(item.person?.networks.orEmpty())} · tap to unlink one",
                onClick = {
                    onDismiss()
                    onManageContact()
                },
            )
        }
        if (!room.isInvite) {
            val context = androidx.compose.ui.platform.LocalContext.current
            SettingsRow(Icons.Outlined.AddToHomeScreen, "Add to home screen", onClick = {
                onDismiss()
                val target = ChatShortcuts.Target(
                    roomId = room.roomId,
                    name = item.name,
                    avatarUrl = item.avatarUrl,
                    network = item.network(room.roomId) ?: Network.forRoom(room, session.userId),
                    accountId = session.userId,
                )
                runner.run("Couldn't add to home screen") {
                    if (!ChatShortcuts.pin(context, session.media, target)) {
                        runner.toast("Your launcher doesn't support adding chats to the home screen")
                    }
                }
            })
        }
        SettingsRow(Icons.Outlined.Info, if (room.isDirect) "Chat info" else "Room info", onClick = {
            onDismiss()
            onOpenDetails()
        })
        SettingsRow(
            Icons.AutoMirrored.Outlined.ExitToApp,
            "Leave",
            tint = MaterialTheme.colorScheme.error,
            titleColor = MaterialTheme.colorScheme.error,
            onClick = {
                onDismiss()
                onLeave()
            },
        )
        Spacer(Modifier.size(24.dp))
    }
}

private fun previewLine(item: ChatListItem): String {
    val room = item.primary
    val text = room.lastMessage ?: return ""
    val sender = room.lastMessageSender
    val body = if (sender != null && (!room.isDirect || sender == "You")) "$sender: $text" else text
    // A merged person: say which network the latest message came from.
    val network = item.network(room.roomId)
    return if (item.rooms.size > 1 && network != null) "${network.label} · $body" else body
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
