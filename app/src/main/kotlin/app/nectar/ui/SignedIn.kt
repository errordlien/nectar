package app.nectar.ui

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.nectar.RoomRequest
import app.nectar.ShareRequest
import app.nectar.core.matrix.AppState
import app.nectar.BridgesRequest
import app.nectar.NectarApplication
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.prefs.AppPrefs
import app.nectar.calls.ChatCalls
import app.nectar.calls.matrix.MatrixCallController
import app.nectar.ui.conversation.CallBanner
import app.nectar.ui.bridges.BridgesScreen
import app.nectar.ui.contacts.ContactsScreen
import app.nectar.ui.conversation.ConversationScreen
import app.nectar.ui.conversation.ConversationViewModel
import app.nectar.ui.conversation.ThreadsScreen
import app.nectar.shortcuts.ChatShortcuts
import app.nectar.share.DirectShare
import app.nectar.share.IncomingShare
import app.nectar.share.ShareHistory
import app.nectar.ui.share.OutgoingShare
import app.nectar.ui.share.ShareScreen
import app.nectar.core.matrix.search.ChatSection
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.nectar.ui.media.LocalMediaLoader
import app.nectar.ui.components.isWideWindow
import app.nectar.ui.profile.UserProfileSheet
import app.nectar.ui.profiles.AddProfileDialog
import app.nectar.ui.profiles.ProfileScreen
import app.nectar.ui.profiles.ProfileSwitcherSheet
import app.nectar.ui.push.NotificationsDialog
import app.nectar.ui.security.LocalSecurityActions
import app.nectar.ui.room.RoomDetailsScreen
import app.nectar.ui.rooms.RoomListScreen
import app.nectar.ui.scheduled.ScheduledScreen
import app.nectar.ui.search.ChatSearchScreen
import app.nectar.ui.search.rememberChatSearch
import app.nectar.ui.settings.SettingsScreen
import app.nectar.ui.spaces.SpaceScreen
import app.nectar.ui.start.StartChatScreen
import org.matrix.rustcomponents.sdk.SyncServiceState

/** The four top-level destinations in the bottom bar. */
private enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    Chats("Chats", Icons.AutoMirrored.Outlined.Chat, Icons.AutoMirrored.Filled.Chat),
    Contacts("Contacts", Icons.Outlined.People, Icons.Filled.People),
    Scheduled("Scheduled", Icons.Outlined.Schedule, Icons.Filled.Schedule),
    Settings("Settings", Icons.Outlined.Settings, Icons.Filled.Settings),
}

/**
 * Screens pushed over the tabs, as strings so the stack survives process
 * death in saved state: `room:<id>` (or `room:<id>|<event id>|<time>` to open
 * at a found message), `details:<id>`, `search:<id>|<section>` (searching one
 * chat; no section means you're about to type), `scheduled:<id>`, `start`, `share`
 * (picking a chat for something shared from another app), `bridges`
 * (bridge logins through Honeycomb), `profile:<id>`, `space:<id>`,
 * `thread:<id>|<event id>` and `threads:<id>`, both on top of their chat.
 */
private object Route {
    fun room(id: String) = "room:$id"
    fun message(target: MessageTarget) = "room:${target.roomId}|${target.eventId}|${target.timestampMillis}"
    fun roomId(route: String) = route.removePrefix("room:").substringBefore('|')
    fun target(route: String): MessageTarget? {
        val (roomId, eventId, time) = route.removePrefix("room:").split('|').takeIf { it.size == 3 } ?: return null
        return MessageTarget(roomId, eventId, time.toLongOrNull() ?: return null)
    }
    fun details(id: String) = "details:$id"
    fun search(id: String, section: ChatSection?) = "search:$id|${section?.name.orEmpty()}"
    fun searchedRoom(route: String) = route.removePrefix("search:").substringBefore('|')
    fun searchedSection(route: String): ChatSection? = ChatSection.entries.firstOrNull { it.name == route.substringAfter('|') }
    fun scheduled(id: String) = "scheduled:$id"
    const val START = "start"
    const val SHARE = "share"
    const val BRIDGES = "bridges"
    fun profile(id: String) = "profile:$id"
    fun space(id: String) = "space:$id"
    fun thread(roomId: String, rootEventId: String) = "thread:$roomId|$rootEventId"
    fun threads(id: String) = "threads:$id"
}

/**
 * Signed-in shell: bottom tabs (Chats, Contacts, Scheduled, Settings) with a
 * small back stack of screens on top (a conversation, its details, new chat).
 */
@Composable
fun SignedInRoot(
    state: AppState.LoggedIn,
    session: MatrixSession?,
    onLogout: (force: Boolean) -> Unit,
    onDismissLogoutWarning: () -> Unit,
) {
    if (state.unsentScheduledOnLogout > 0) {
        val n = state.unsentScheduledOnLogout
        AlertDialog(
            onDismissRequest = onDismissLogoutWarning,
            title = { Text("Scheduled messages still pending") },
            text = {
                Text(
                    "$n scheduled ${if (n == 1) "message is" else "messages are"} held by your server and " +
                        "couldn't be cancelled (are you offline?). If you sign out now, " +
                        "${if (n == 1) "it" else "they"} will still be sent.",
                )
            },
            confirmButton = { TextButton(onClick = { onLogout(true) }) { Text("Sign out anyway") } },
            dismissButton = { TextButton(onClick = onDismissLogoutWarning) { Text("Stay signed in") } },
        )
    }
    if (session == null) {
        StartingUp(state, onLogout = { onLogout(false) })
        return
    }
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val prefs by AppPrefs.get(context).state.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(Tab.Chats) }
    var stack by rememberSaveable { mutableStateOf(listOf<String>()) }
    /** Something shared from another app while its chat picker is open. Not saved: its files are only in memory. */
    var sharing by remember { mutableStateOf<IncomingShare?>(null) }
    /** A message being forwarded; [sharing] then only previews it in the picker. */
    var forwarding by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    fun push(route: String) {
        stack = stack + route
    }
    fun pop() {
        if (stack.lastOrNull() == Route.SHARE) {
            sharing?.discard()
            sharing = null
            forwarding = null
        }
        stack = stack.dropLast(1)
    }
    fun openRoom(roomId: String) {
        // Opening a chat from anywhere replaces whatever was on top of the tabs.
        stack = listOf(Route.room(roomId))
    }
    fun openMessage(target: MessageTarget) {
        stack = listOf(Route.message(target))
    }
    fun forward(entry: TimelineEntry.Message) {
        // Same picker as "Share via"; back returns to this chat.
        sharing?.discard()
        sharing = forwardPreview(entry)
        forwarding = entry
        push(Route.SHARE)
    }
    // Keeps the chat list's search and scroll position while a chat is open on top of it.
    val tabStates = rememberSaveableStateHolder()

    // The conversation stays open while its details are on top of it.
    val openRoute = stack.lastOrNull { it.startsWith("room:") }
    val openRoomId = openRoute?.let(Route::roomId)
    val conversations = viewModel(key = "conversations:${state.userId}") { ConversationViewModel(app) }
    // A thread on top of its chat, which stays open under it.
    val openThread = stack.lastOrNull { it.startsWith("thread:") }
    val thread = viewModel(key = "thread:${state.userId}") { ConversationViewModel(app) }
    LaunchedEffect(session, openThread) {
        if (openThread != null) {
            val (room, root) = openThread.removePrefix("thread:").split('|', limit = 2)
            thread.open(session, room, thread = root)
        } else {
            thread.closeConversation()
        }
    }
    // What you were typing, and where you were, is still there when you come back from a thread.
    val chatStates = rememberSaveableStateHolder()
    DisposableEffect(openRoute) { onDispose { openRoute?.let(chatStates::removeState) } }
    /** A tapped bridge alert, while the bridges it opened are on screen. */
    var bridgesRequest by remember { mutableStateOf<BridgesRequest?>(null) }
    LaunchedEffect(stack) { if (Route.BRIDGES !in stack) bridgesRequest = null }
    // "Share via" Nectar: straight into the chat picked in Android's share
    // sheet, else our own picker first.
    val shareScope = rememberCoroutineScope()
    fun deliverShare(roomId: String, share: IncomingShare) {
        sharing = null
        forwarding = null
        conversations.stageShare(session, roomId, share)
        ShareHistory.get(app).record(roomId)
        ChatShortcuts.reportShared(app, roomId)
        shareScope.launch { DirectShare.publish(app, session, prefs.mergeContactsInChatList, force = true) }
        openRoom(roomId)
    }
    LaunchedEffect(session) {
        val nectar = app as NectarApplication
        nectar.requestsFor(session.userId, session.profiles.view.value.profile.id).collect { request ->
            when (request) {
                is RoomRequest -> openRoom(request.chat.roomId)
                is BridgesRequest -> {
                    sharing?.discard()
                    sharing = null
                    forwarding = null
                    bridgesRequest = request
                    stack = listOf(Route.BRIDGES)
                }
                is ShareRequest -> {
                    val share = request.share
                    // Our own shortcut picked in the share sheet: that chat, no picker.
                    val direct = share.roomId
                    if (direct != null) {
                        deliverShare(direct, share)
                    } else {
                        sharing?.takeIf { it !== share }?.discard()
                        sharing = share
                        forwarding = null
                        stack = listOf(Route.SHARE)
                    }
                }
            }
            nectar.requestTaken(request)
        }
    }
    // Keep the share sheet's Direct Share row current once the chat list has loaded.
    LaunchedEffect(session) {
        session.rooms.state.first { it.loaded }
        delay(5_000)
        DirectShare.publish(app, session, prefs.mergeContactsInChatList)
    }
    LifecycleResumeEffect(openRoomId) {
        (app as NectarApplication).visibleChat = openRoomId?.let { ChatKey(session.userId, it) }
        onPauseOrDispose { (app as NectarApplication).visibleChat = null }
    }
    val linkedRoomIds by conversations.openRoomIds.collectAsStateWithLifecycle()
    LifecycleResumeEffect(linkedRoomIds) {
        (app as NectarApplication).visibleLinkedChats = linkedRoomIds.mapTo(HashSet()) { ChatKey(session.userId, it) }
        onPauseOrDispose { (app as NectarApplication).visibleLinkedChats = emptySet() }
    }
    LaunchedEffect(session, openRoute) {
        if (openRoute != null) {
            conversations.open(session, Route.roomId(openRoute), Route.target(openRoute))
        } else {
            conversations.closeConversation()
        }
    }
    LaunchedEffect(session) { session.search.startIndexing() }
    // Chats you open go to the top of the app icon's long-press menu.
    LaunchedEffect(session, openRoomId) {
        val target = openRoomId?.let { ChatShortcuts.describe(session, it) } ?: return@LaunchedEffect
        ChatShortcuts.reportOpened(app, session.media, target)
    }
    // Kept while a message it found is on top, so back returns to the same results.
    val chatSearch = stack.lastOrNull { it.startsWith("search:") }?.let { route ->
        key(route) { rememberChatSearch(session, Route.searchedRoom(route), Route.searchedSection(route), prefs.mergeContactsInChatList) }
    }
    var viewingUser by rememberSaveable { mutableStateOf<String?>(null) }
    viewingUser?.let { userId ->
        CompositionLocalProvider(LocalMediaLoader provides session.media) {
            UserProfileSheet(session, userId, onOpenRoom = {
                viewingUser = null
                openRoom(it)
            }, onDismiss = { viewingUser = null })
        }
    }
    var showNotifications by rememberSaveable { mutableStateOf(false) }
    if (showNotifications) {
        NotificationsDialog((app as NectarApplication).pushManager, onDismiss = { showNotifications = false })
    }

    val switcher = (app as NectarApplication).profiles
    val entries by switcher.entries.collectAsStateWithLifecycle(emptyList())
    var showProfiles by rememberSaveable { mutableStateOf(false) }
    var addingProfile by rememberSaveable { mutableStateOf(false) }
    if (showProfiles) {
        ProfileSwitcherSheet(
            entries,
            onSelect = {
                showProfiles = false
                if (!it.isCurrent) switcher.select(it)
            },
            onEdit = {
                showProfiles = false
                push(Route.profile(it.profile.id))
            },
            onAdd = {
                showProfiles = false
                addingProfile = true
            },
            onDismiss = { showProfiles = false },
        )
    }
    if (addingProfile) {
        AddProfileDialog(
            userId = session.userId,
            firstColor = entries.size,
            onAdd = { name, color, newLogin ->
                addingProfile = false
                if (newLogin) {
                    switcher.addWithNewAccount(name, color)
                } else {
                    shareScope.launch {
                        try {
                            // Straight to choosing its bridges.
                            push(Route.profile(session.profiles.add(name, color).id))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(app, "Couldn't add the profile: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onDismiss = { addingProfile = false },
        )
    }

    CompositionLocalProvider(LocalMediaLoader provides session.media) {
        val top = stack.lastOrNull()
        if (top != null) {
            BackHandler { pop() }
            when {
                top.startsWith("room:") -> {
                    val calls = (app as NectarApplication).matrixCalls
                    val rooms by session.rooms.state.collectAsStateWithLifecycle()
                    val contacts by session.contacts.state.collectAsStateWithLifecycle()
                    val timeline by conversations.entries.collectAsStateWithLifecycle()
                    val matrixRoom = remember(openRoomId, rooms, contacts, timeline) {
                        openRoomId?.let { ChatCalls.matrixRoom(session, it, timeline) }
                }
                chatStates.SaveableStateProvider(top) {
                    ConversationScreen(
                        conversations,
                        onBack = ::pop,
                        onOpenScheduled = { openRoomId?.let { push(Route.scheduled(it)) } },
                        onOpenDetails = { openRoomId?.let { push(Route.details(it)) } },
                        onSearch = { openRoomId?.let { push(Route.search(it, null)) } },
                        onOpenUser = { viewingUser = it },
                        callOptions = {
                            openRoomId?.let { ChatCalls.options(app, session, it, conversations.entries.value) } ?: emptyList()
                        },
                        onVideoCall = matrixRoom?.let { room ->
                            { context.startActivity(MatrixCallController.intent(context, ChatKey(session.userId, room), video = true)) }
                        },
                        callBanner = { matrixRoom?.let { CallBanner(session.matrixCalls, calls, ChatKey(session.userId, it)) } },
                        onForward = ::forward,
                        onOpenThread = { message ->
                            val root = message.threadToOpen
                            val room = message.roomId ?: openRoomId
                            if (root != null && room != null) push(Route.thread(room, root))
                        },
                        onOpenThreads = { openRoomId?.let { push(Route.threads(it)) } },
                    )
                }
                }
                top.startsWith("thread:") -> key(top) {
                    ConversationScreen(
                        thread,
                        onBack = ::pop,
                        onOpenScheduled = {},
                        onOpenDetails = {},
                        onSearch = {},
                        onOpenUser = { viewingUser = it },
                        onForward = ::forward,
                    )
                }
                top.startsWith("threads:") -> {
                    val roomId = top.removePrefix("threads:")
                    val contacts by session.contacts.state.collectAsStateWithLifecycle()
                    val chatRooms = remember(roomId, linkedRoomIds, contacts) {
                        val who = contacts.personForRoom(roomId)
                        linkedRoomIds.ifEmpty { listOf(roomId) }.map { id -> id to who?.identities?.firstOrNull { id in it.roomIds }?.network }
                    }
                    ThreadsScreen(session, chatRooms, onBack = ::pop, onOpen = { room, root -> push(Route.thread(room, root)) })
                }
                top.startsWith("details:") -> {
                    val roomId = top.removePrefix("details:")
                    RoomDetailsScreen(
                        session = session,
                        roomId = roomId,
                        onBack = ::pop,
                        onOpenRoom = ::openRoom,
                        onOpenScheduled = { push(Route.scheduled(roomId)) },
                        onSearch = { push(Route.search(roomId, it)) },
                        onLeft = { stack = emptyList() },
                    )
                }
                top.startsWith("search:") -> chatSearch?.let {
                    // On top of the search, so back returns to it.
                    ChatSearchScreen(it, onBack = ::pop, onOpenMessage = { target -> push(Route.message(target)) })
                }
                top.startsWith("scheduled:") -> ScheduledScreen(session, roomId = top.removePrefix("scheduled:"), onBack = ::pop)
                top.startsWith("profile:") -> ProfileScreen(session, top.removePrefix("profile:"), onBack = ::pop)
                top.startsWith("space:") -> key(top) {
                    SpaceScreen(
                        session,
                        top.removePrefix("space:"),
                        mergeContacts = prefs.mergeContactsInChatList,
                        onOpenSpace = { push(Route.space(it)) },
                        onOpenRoom = ::openRoom,
                        onBack = ::pop,
                    )
                }
                top == Route.START -> StartChatScreen(session, onBack = ::pop, onOpenRoom = ::openRoom)
                top == Route.BRIDGES -> BridgesScreen(
                    session,
                    onBack = ::pop,
                    request = bridgesRequest,
                    onRequestTaken = { bridgesRequest = null },
                )
                top == Route.SHARE -> {
                    val share = sharing
                    if (share == null) {
                        // Process death lost what was shared; nothing to pick a chat for.
                        LaunchedEffect(top) { pop() }
                    } else {
                        ShareScreen(
                            session = session,
                            share = share,
                            mergeContacts = prefs.mergeContactsInChatList,
                            onPick = { roomId ->
                                val message = forwarding
                                if (message != null) {
                                    sharing = null
                                    forwarding = null
                                    conversations.forward(message, roomId)
                                    ShareHistory.get(app).record(roomId)
                                    openRoom(roomId)
                                } else {
                                    deliverShare(roomId, share)
                                }
                            },
                            onCancel = ::pop,
                        )
                    }
                }
                else -> LaunchedEffect(top) { pop() }
            }
            return@CompositionLocalProvider
        }

        val scheduledCount = session.scheduled.collectAsStateWithLifecycle(emptyList()).value.size
        val suggestions = session.contacts.state.collectAsStateWithLifecycle().value.suggestions.size
        val badgeCount: (Tab) -> Int = { t ->
            when (t) {
                Tab.Scheduled -> scheduledCount
                Tab.Contacts -> suggestions
                else -> 0
            }
        }
        val tabContent = @Composable {
            if (tab != Tab.Chats) BackHandler { tab = Tab.Chats }
            when (tab) {
                Tab.Chats -> tabStates.SaveableStateProvider(Tab.Chats.name) {
                    RoomListScreen(
                        session = session,
                        mergeContacts = prefs.mergeContactsInChatList,
                        sort = prefs.chatListSort,
                        onSortChange = { sort -> AppPrefs.get(context).update { it.copy(chatListSort = sort) } },
                        onOpenRoom = ::openRoom,
                        onOpenMessage = ::openMessage,
                        onOpenDetails = { push(Route.details(it)) },
                        onOpenSpace = { push(Route.space(it)) },
                        onStartChat = { push(Route.START) },
                        profile = entries.firstOrNull { it.isCurrent }.takeIf { entries.size > 1 },
                        onOpenProfiles = { showProfiles = true },
                        onOpenNotifications = { showNotifications = true },
                    )
                }
                Tab.Contacts -> ContactsScreen(session.contacts, onOpenRoom = ::openRoom)
                Tab.Scheduled -> ScheduledScreen(session, roomId = null, onBack = null)
                Tab.Settings -> SettingsScreen(
                    account = state,
                    session = session,
                    onOpenNotifications = { showNotifications = true },
                    onOpenSecurity = LocalSecurityActions.current?.openSettings,
                    onOpenProfiles = { showProfiles = true },
                    onOpenBridges = { push(Route.BRIDGES) },
                    onLogout = { onLogout(false) },
                )
            }
        }
        if (isWideWindow()) {
            // Tablets, foldables and landscape: a side rail leaves the full height for content.
            Row(Modifier.fillMaxSize()) {
                NavigationRail {
                    Spacer(Modifier.weight(1f))
                    Tab.entries.forEach { t ->
                        NavigationRailItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { TabIcon(t, tab == t, badgeCount(t)) },
                            label = { Text(t.label, maxLines = 1) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
                // The rail pads for the start-side system bars; the tab must not again.
                Column(Modifier.weight(1f).consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start))) {
                    tabContent()
                }
            }
        } else {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t,
                                onClick = { tab = t },
                                icon = { TabIcon(t, tab == t, badgeCount(t)) },
                                label = { Text(t.label, maxLines = 1) },
                            )
                        }
                    }
                },
                // Each tab draws its own top bar, which pads for the status bar itself.
                contentWindowInsets = WindowInsets(0),
            ) { padding ->
                // Only the bottom bar's space is ours, and it already covers the
                // navigation bar. Consuming the status bar here (the old bug) made every
                // tab's top bar draw under it.
                Column(
                    Modifier
                        .padding(padding)
                        .consumeWindowInsets(padding),
                ) {
                    tabContent()
                }
            }
        }
    }
}

@Composable
private fun TabIcon(t: Tab, selected: Boolean, count: Int) {
    BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
        Icon(if (selected) t.selectedIcon else t.icon, contentDescription = null)
    }
}

/** Shown until the chat list is ready; offers sign-out if start-up failed. */
@Composable
private fun StartingUp(state: AppState.LoggedIn, onLogout: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.syncState == SyncServiceState.ERROR) {
            Text("Couldn't start syncing with ${state.homeserver}.", style = MaterialTheme.typography.titleMedium)
            Text(
                "Restart the app to try again, or sign out and back in.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            CircularProgressIndicator()
        }
        OutlinedButton(onClick = onLogout, enabled = !state.signingOut) {
            Text(if (state.signingOut) "Signing out…" else "Sign out")
        }
    }
}

/** What the chat picker shows for a message being forwarded. Nothing is copied yet. */
private fun forwardPreview(message: TimelineEntry.Message): IncomingShare {
    val (text, types) = when (val body = message.body) {
        is MessageBody.Attachment -> body.caption to listOf(body.mimetype)
        is MessageBody.Voice -> null to listOf(body.mimetype ?: "audio/ogg")
        else -> OutgoingShare.textFor(body) to emptyList()
    }
    return IncomingShare(text, types, CompletableDeferred(emptyList()), roomId = null, isForward = true)
}
