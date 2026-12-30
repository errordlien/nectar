package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListOrdering
import app.nectar.core.matrix.contacts.Network
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.search.MessageTarget
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.profiles.ProfileSwitcher
import app.nectar.desktop.OpenChat
import java.io.File
import kotlinx.coroutines.delay
import app.nectar.core.matrix.security.DeviceTrust
import app.nectar.core.matrix.security.VerificationStep
import app.nectar.core.matrix.settings.forSettings

@Composable
fun NectarDesktopApp(
    accounts: Accounts,
    profiles: ProfileSwitcher,
    shortcuts: ShortcutRouter,
    onVisibleChatsChanged: (Set<ChatKey>) -> Unit,
    openRequests: StateFlow<OpenChat?>,
    onOpenRequestHandled: () -> Unit,
    onOpenChat: (ChatKey) -> Unit,
    notificationsSupported: Boolean,
    onTestNotification: () -> Boolean,
) {
    val slot by accounts.current.collectAsState()
    val slots by accounts.slots.collectAsState()
    val settingsSlot by remember(accounts) { accounts.forSettings }.collectAsState(null)
    // Worth naming only when there's a choice.
    val settingsAccount = settingsSlot?.userId?.takeIf { slots.size > 1 }
    // Nothing on screen may carry over from one account to another.
    key(slot.id) {
        val controller = slot.controller
        val state by controller.state.collectAsState()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                UpdateBanner()
                Box(Modifier.weight(1f)) {
                    when (val s = state) {
                        AppState.Loading -> Centered { CircularProgressIndicator() }
                        is AppState.LoggedOut -> LoginScreen(
                            s,
                            controller,
                            title = profiles.pendingName(slot.id)?.let { "Sign in for $it" } ?: "Sign in to Nectar",
                            onLeave = if (accounts.canCancelAdd()) profiles::cancelAdd else null,
                        )
                        is AppState.LoggedIn -> {
                            val session by controller.session.collectAsState()
                            val current = session
                            if (current == null) {
                                Centered {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        CircularProgressIndicator()
                                        Spacer(Modifier.height(16.dp))
                                        Text("Connecting to ${s.homeserver}…")
                                    }
                                }
                            } else {
                                val profile = current.profiles.view.collectAsState().value.profile
                                // Nor from one profile to another.
                                key(profile.id) {
                                    SignedIn(
                                        s, current, profile.id, controller, profiles, shortcuts, onVisibleChatsChanged,
                                        openRequests, onOpenRequestHandled, onOpenChat, notificationsSupported, onTestNotification, settingsAccount,
                                    )
                                }
                            }
                            LogoutWarning(s, controller)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Window-wide keyboard shortcuts. Main.kt feeds the window's key events in;
 * the signed-in screen installs the handler.
 */
class ShortcutRouter {
    internal var handler: (KeyEvent) -> Boolean = { false }
    fun handle(event: KeyEvent): Boolean = handler(event)
}

@Composable
private fun SignedIn(
    state: AppState.LoggedIn,
    session: MatrixSession,
    profileId: String,
    controller: SessionController,
    profiles: ProfileSwitcher,
    shortcuts: ShortcutRouter,
    onVisibleChatsChanged: (Set<ChatKey>) -> Unit,
    openRequests: StateFlow<OpenChat?>,
    onOpenRequestHandled: () -> Unit,
    onOpenChat: (ChatKey) -> Unit,
    notificationsSupported: Boolean,
    onTestNotification: () -> Boolean,
    settingsAccount: String?,
) {
    var selected by remember(session) { mutableStateOf<ChatListItem?>(null) }
    /** A found message [selected] is open at, instead of at its latest messages. */
    var target by remember(session) { mutableStateOf<MessageTarget?>(null) }
    /** The open chat's search and media panel. */
    var panel by remember(session, selected?.key) { mutableStateOf<ChatPanel?>(null) }
    var showScheduled by remember { mutableStateOf(false) }
    var showRecovery by remember { mutableStateOf(false) }
    var showEncrypt by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var showSwitcher by remember { mutableStateOf(false) }
    var showShortcuts by remember { mutableStateOf(false) }
    var showNotifications by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showGeneral by remember { mutableStateOf(false) }
    var showUpdates by remember { mutableStateOf(false) }
    var showBridges by remember { mutableStateOf(false) }
    val profileEntries by profiles.entries.collectAsState(emptyList())
    var showProfiles by remember { mutableStateOf(false) }
    var addingProfile by remember { mutableStateOf(false) }
    /** The profile being changed. */
    var editingProfile by remember { mutableStateOf<String?>(null) }
    // Only servers that run Honeycomb get the Bridges menu item.
    val honeycomb by produceState<String?>(null, session) { value = session.honeycomb.discover() }
    /** The message whose Forward was clicked, while its chat picker is open. */
    var forwarding by remember { mutableStateOf<TimelineEntry.Message?>(null) }
    var forwardError by remember { mutableStateOf<String?>(null) }
    val security by session.security.state.collectAsState()
    val verifyStep by session.security.verification.step.collectAsState()
    // Ask once per run, like Android's "Confirm it's you"; "Later" hides it.
    LaunchedEffect(security.needsVerification) { if (security.needsVerification) showConfirm = true }
    LaunchedEffect(showConfirm) { if (showConfirm) session.security.refreshOtherDevices() }
    LaunchedEffect(selected == null) { if (selected == null) onVisibleChatsChanged(emptySet()) }

    val model = remember(session) { ChatListModel() }
    val rooms by session.rooms.state.collectAsState()
    val contacts by session.contacts.state.collectAsState()
    LaunchedEffect(model.filter, model.query) { session.rooms.setFilter(model.filter, model.query) }
    LaunchedEffect(session, model.query) { session.search.setQuery(model.query) }
    LaunchedEffect(session) { session.search.startIndexing() }
    // Load the whole chat list, not a page at a time: linked contacts are built
    // from the DMs that have loaded, so an older chat on another network would
    // otherwise be missing from a person (Android fills in as you scroll). The
    // network rail filters need every room too. Cheap on a PC.
    LaunchedEffect(session) { session.rooms.setLoadAll(true) }
    val grouped = remember(rooms, contacts) { ChatListGrouping.group(rooms.rooms, contacts) }
    val networks = remember(grouped, model.network, model.query.isBlank()) {
        val found = ChatListOrdering.availableNetworks(grouped, session.userId)
        // A search may match only messages there, so the picked network stays while you search.
        val picked = model.network
        if (model.query.isNotBlank() && picked != null && picked !in found) found + picked else found
    }
    // A network that has no chats left falls back to All.
    LaunchedEffect(networks) { if (model.network != null && model.network !in networks) model.network = null }
    val items = remember(grouped, model.network, model.sort) {
        ChatListOrdering.sort(ChatListOrdering.filter(grouped, model.network, session.userId), model.sort)
    }
    val counts = remember(grouped) { railCounts(grouped, session.userId) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun open(item: ChatListItem) {
        selected = item
        target = null
        val i = items.indexOfFirst { it.key == item.key }
        if (i >= 0) scope.launch { listState.animateScrollToItem((i - 3).coerceAtLeast(0)) }
    }

    /**
     * Opens the chat holding [roomId], which the filtered list may not have
     * loaded, at [message] if given.
     */
    fun openFound(roomId: String, message: MessageTarget? = null) {
        scope.launch {
            val found = session.rooms.summaries(contacts.personForRoom(roomId)?.roomIds ?: listOf(roomId))
                .sortedByDescending { it.lastMessageTimestampMillis ?: 0 }
            val item = ChatListGrouping.group(found, contacts).firstOrNull { i -> i.rooms.any { it.roomId == roomId } } ?: return@launch
            selected = item
            target = message
        }
    }

    fun pickNetwork(n: Network?) {
        model.network = n
        scope.launch { listState.scrollToItem(0) }
    }

    // A clicked notification opens its chat, even on another network's tab.
    val openRequest by openRequests.collectAsState()
    LaunchedEffect(openRequest, grouped) {
        val request = openRequest ?: return@LaunchedEffect
        // For another account or profile: its own screen takes it.
        if (request.chat.accountId != session.userId || (request.profileId ?: profileId) != profileId) return@LaunchedEffect
        val roomId = request.chat.roomId
        val item = grouped.firstOrNull { g -> g.rooms.any { it.roomId == roomId } } ?: return@LaunchedEffect
        if (model.network != null && model.network !in ChatListOrdering.networks(item, session.userId)) pickNetwork(null)
        open(item)
        onOpenRequestHandled()
    }

    DisposableEffect(shortcuts) {
        shortcuts.handler = handler@{ e ->
            if (e.type != KeyEventType.KeyDown) return@handler false
            when {
                e.isCtrlPressed && e.key == Key.K -> { showSwitcher = true; true }
                e.isCtrlPressed && e.key == Key.Slash -> { showShortcuts = true; true }
                e.isCtrlPressed && e.isShiftPressed && e.key == Key.F -> { if (selected != null) panel = ChatPanel.Search; true }
                e.isCtrlPressed && e.key == Key.F -> { runCatching { model.searchFocus.requestFocus() }; true }
                e.isCtrlPressed && e.key == Key.Zero -> { pickNetwork(null); true }
                e.isCtrlPressed && e.key in digitKeys -> {
                    networks.getOrNull(digitKeys.indexOf(e.key))?.let { pickNetwork(it) }
                    true
                }
                e.isAltPressed && (e.key == Key.DirectionUp || e.key == Key.DirectionDown) -> {
                    if (items.isNotEmpty()) {
                        val cur = items.indexOfFirst { it.key == selected?.key }
                        val next = when {
                            cur < 0 -> 0
                            e.key == Key.DirectionUp -> (cur - 1).coerceAtLeast(0)
                            else -> (cur + 1).coerceAtMost(items.lastIndex)
                        }
                        open(items[next])
                    }
                    true
                }
                else -> false
            }
        }
        onDispose { shortcuts.handler = { false } }
    }

    Column(Modifier.fillMaxSize()) {
        SecurityBanner(session, onVerify = { showConfirm = true })
        Row(Modifier.fillMaxSize()) {
            NetworkRail(
                profiles = profileEntries,
                onSelectProfile = profiles::select,
                onManageProfiles = { showProfiles = true },
                onAddProfile = { addingProfile = true },
                networks = networks,
                selected = model.network,
                counts = counts,
                signingOut = state.signingOut,
                onSelect = ::pickNetwork,
                onQuickSwitch = { showSwitcher = true },
                onShowScheduled = { showScheduled = true },
                onShowShortcuts = { showShortcuts = true },
                onVerify = { showConfirm = true },
                onEncryptStorage = if (session.storageEncrypted) null else ({ showEncrypt = true }),
                onShowNotifications = { showNotifications = true },
                onShowSettings = { showSettings = true },
                onShowGeneral = { showGeneral = true },
                onShowBridges = if (honeycomb != null) ({ showBridges = true }) else null,
                onShowUpdates = { showUpdates = true },
                onSignOut = { controller.logout() },
            )
            ChatListPane(
                model = model,
                items = items,
                loaded = rooms.loaded,
                syncState = state.syncState,
                userId = state.userId,
                session = session,
                selectedKey = selected?.key,
                listState = listState,
                onSelect = {
                    selected = it
                    target = null
                },
                contacts = contacts,
                chatRoomIds = remember(rooms.rooms) { rooms.rooms.mapTo(HashSet()) { it.roomId } },
                openMessage = target,
                onOpenPerson = { openFound(it.roomIds.first()) },
                onOpenMessage = { openFound(it.roomId, it) },
                modifier = Modifier.width(320.dp).fillMaxHeight(),
            )
            VerticalDivider()
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // The live row, so linking/unlinking or new rooms show up while it's open.
                val item = selected?.let { s ->
                    grouped.firstOrNull { it.key == s.key }
                        // Not in a filtered list: still show a new name.
                        ?: s.copy(person = s.person?.let { contacts.personForRoom(s.primary.roomId) ?: it })
                }
                CallElsewhereBar(session.userId, shownRooms = item?.rooms.orEmpty().mapTo(HashSet()) { it.roomId }, onReturn = onOpenChat)
                if (item == null) {
                    Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "Pick a chat on the left.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "Ctrl+K jumps to any chat. Ctrl+/ lists every shortcut.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    CompositionLocalProvider(LocalForwardMessage provides { forwarding = it }) {
                        ConversationPane(
                            session,
                            item,
                            target = target,
                            onLeaveTarget = { target = null },
                            onRoomsChanged = { rooms -> onVisibleChatsChanged(rooms.mapTo(HashSet()) { ChatKey(session.userId, it) }) },
                            panel = panel,
                            onPanelChange = { panel = it },
                            onOpenMessage = { target = it },
                        )
                    }
                }
            }
        }
    }
    if (showSwitcher) {
        QuickSwitcher(
            items = grouped,
            session = session,
            onOpen = {
                showSwitcher = false
                // Show it even if the rail was on another network.
                if (model.network != null && model.network !in ChatListOrdering.networks(it, session.userId)) pickNetwork(null)
                open(it)
            },
            onDismiss = { showSwitcher = false },
        )
    }
    forwarding?.let { message ->
        QuickSwitcher(
            items = remember(grouped) { grouped.filter { g -> g.rooms.any { !it.isInvite } } },
            session = session,
            title = "Forward to…",
            action = "send",
            onOpen = { target ->
                forwarding = null
                val roomId = target.rooms.firstOrNull { !it.isInvite }?.roomId ?: return@QuickSwitcher
                if (model.network != null && model.network !in ChatListOrdering.networks(target, session.userId)) pickNetwork(null)
                open(target)
                scope.launch {
                    // Decrypted copies of forwarded files live here only until the send queue has them.
                    val dir = forwardTempDir()
                    runCatching {
                        val timeline = session.openConversation(roomId)
                        try {
                            timeline.forward(message.body, session.media::content, dir)
                            // The send queue owns the upload now; give it a moment before dropping this timeline.
                            delay(5_000)
                        } finally {
                            timeline.close()
                            dir.deleteRecursively()
                        }
                    }.onFailure { if (it !is kotlin.coroutines.cancellation.CancellationException) forwardError = "Couldn't forward to ${target.name}: ${it.message ?: it}" }
                }
            },
            onDismiss = { forwarding = null },
        )
    }
    forwardError?.let { err ->
        AlertDialog(
            onDismissRequest = { forwardError = null },
            confirmButton = { TextButton(onClick = { forwardError = null }) { Text("OK") } },
            title = { Text("Forward failed") },
            text = { Text(err) },
        )
    }
    if (showShortcuts) ShortcutsDialog(onDismiss = { showShortcuts = false })
    if (showNotifications) {
        NotificationsDialog(supported = notificationsSupported, onTest = onTestNotification, onDismiss = { showNotifications = false })
    }
    if (showGeneral) GeneralSettingsDialog(settingsAccount, onDismiss = { showGeneral = false })
    if (showSettings) SendingSettingsDialog(onDismiss = { showSettings = false })
    if (showUpdates) UpdatesDialog(onDismiss = { showUpdates = false })
    if (showBridges) BridgesDialog(session, onDismiss = { showBridges = false })
    if (showProfiles) {
        ProfilesDialog(
            // Another account's profiles can be changed once it's on screen.
            entries = profileEntries.filter { it.userId == session.userId },
            onEdit = {
                showProfiles = false
                editingProfile = it.profile.id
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
            session = session,
            firstColor = profileEntries.size,
            onNewLogin = { name, color ->
                addingProfile = false
                profiles.addWithNewAccount(name, color)
            },
            onAdded = {
                addingProfile = false
                editingProfile = it
            },
            onDismiss = { addingProfile = false },
        )
    }
    editingProfile?.let { id -> ProfileDialog(session, id, onDismiss = { editingProfile = null }) }
    if (showScheduled) ScheduledDialog(session, onDismiss = { showScheduled = false })
    if (showConfirm && security.device != DeviceTrust.Verified && verifyStep is VerificationStep.Idle && !showRecovery) {
        ConfirmIdentityDialog(
            hasOtherDevices = security.hasOtherDevices,
            onVerifyWithDevice = {
                showConfirm = false
                session.security.verification.verifyThisDevice()
            },
            onEnterRecoveryKey = { showConfirm = false; showRecovery = true },
            onDismiss = { showConfirm = false; session.security.skipPrompt() },
        )
    }
    if (showEncrypt) {
        EncryptStorageDialog(
            onSignOut = { showEncrypt = false; controller.logout() },
            onDismiss = { showEncrypt = false },
        )
    }
    if (showRecovery) RecoveryKeyDialog(session, onDismiss = { showRecovery = false })
    // Also pops up when another device asks to verify this PC.
    VerificationDialog(session.security.verification)
}

@Composable
private fun LogoutWarning(state: AppState.LoggedIn, controller: SessionController) {
    if (state.unsentScheduledOnLogout == 0) return
    AlertDialog(
        onDismissRequest = controller::dismissLogoutWarning,
        title = { Text("Scheduled messages couldn't be cancelled") },
        text = {
            Text(
                "${state.unsentScheduledOnLogout} scheduled message(s) are held by your server and couldn't be " +
                    "cancelled, probably because you're offline. If you sign out now they'll still be sent.",
            )
        },
        confirmButton = { TextButton(onClick = { controller.logout(force = true) }) { Text("Sign out anyway") } },
        dismissButton = { TextButton(onClick = controller::dismissLogoutWarning) { Text("Stay signed in") } },
    )
}

@Composable
fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

private val digitKeys = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

/** Unread chats per network for the rail; the null key counts every network. */
private fun railCounts(items: List<ChatListItem>, ownUserId: String): Map<Network?, RailCount> {
    val unread = HashMap<Network?, Int>()
    val mentions = HashMap<Network?, Int>()
    items.forEach { item ->
        val isUnread = item.unreadMentions > 0 || (item.unreadMessages > 0 && !item.primary.isMuted)
        val keys: List<Network?> = listOf(null) + ChatListOrdering.networks(item, ownUserId)
        keys.distinct().forEach { k ->
            if (isUnread) unread[k] = (unread[k] ?: 0) + 1
            if (item.unreadMentions > 0) mentions[k] = (mentions[k] ?: 0) + item.unreadMentions
        }
    }
    return (unread.keys + mentions.keys).associateWith { RailCount(unread[it] ?: 0, mentions[it] ?: 0) }
}

/**
 * A fresh folder for one forward's downloaded files, under the system temp
 * folder. They are decrypted, so the caller deletes it when the send is done;
 * folders left by an earlier run that ended mid-forward are removed here.
 */
private fun forwardTempDir(): File {
    val root = File(System.getProperty("java.io.tmpdir"), "nectar-forward").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(1)
    root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    return File(root, java.util.UUID.randomUUID().toString()).apply { mkdirs() }
}
