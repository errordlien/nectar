package app.nectar.ui.room

import app.nectar.ui.components.readableWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import app.nectar.prefs.AppPrefs
import app.nectar.push.LowPriorityRooms
import app.nectar.translation.AutoTranslateRooms
import app.nectar.shortcuts.ChatShortcuts
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.rooms.MemberRole
import app.nectar.core.matrix.rooms.NotificationLevel
import app.nectar.core.matrix.rooms.RoomController
import app.nectar.core.matrix.rooms.RoomMember
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.search.ChatSection
import app.nectar.ui.components.ActionTile
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.NetworkChip
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.SwitchRow
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.contacts.PersonSheet
import app.nectar.ui.contacts.RenamePersonDialog
import app.nectar.ui.profile.UserProfileSheet
import app.nectar.ui.search.icon

/** Opens a [RoomController] for [roomId] and closes it when the caller leaves composition. */
@Composable
fun rememberRoomController(session: MatrixSession, roomId: String): RoomController? {
    var controller by remember(roomId) { mutableStateOf<RoomController?>(null) }
    LaunchedEffect(session, roomId) {
        controller = runCatching { session.roomController(roomId) }.getOrNull()
    }
    val current by rememberUpdatedState(controller)
    DisposableEffect(session, roomId) {
        onDispose { current?.close() }
    }
    return controller
}

/**
 * Room or chat info, modelled on Element X's room details and Signal's
 * conversation settings: who's in it, notifications, favourite, encryption,
 * linked contact accounts, invite, leave and block.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RoomDetailsScreen(
    session: MatrixSession,
    roomId: String,
    onBack: () -> Unit,
    onOpenRoom: (String) -> Unit,
    onOpenScheduled: () -> Unit,
    /** Opens the chat's search; null to type first, or a section to look through. */
    onSearch: (ChatSection?) -> Unit,
    onLeft: () -> Unit,
) {
    val controller = rememberRoomController(session, roomId)
    val runner = rememberActionRunner()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val people by session.contacts.state.collectAsStateWithLifecycle()
    val scheduled by session.scheduler.messages.collectAsStateWithLifecycle()
    val ignored by session.account.ignoredUsers.collectAsStateWithLifecycle()

    if (controller == null) {
        Scaffold(topBar = { DetailsTopBar("", onBack) }) { p ->
            Column(Modifier.padding(p).fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
            }
        }
        return
    }
    val details by controller.details.collectAsStateWithLifecycle()
    val members by controller.members.collectAsStateWithLifecycle()
    val level by controller.notifications.collectAsStateWithLifecycle()
    LaunchedEffect(controller) { runCatching { controller.loadMembers() } }

    var editing by remember { mutableStateOf<String?>(null) }
    var pickingLevel by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmEncrypt by remember { mutableStateOf(false) }
    var inviting by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var managingPerson by remember { mutableStateOf(false) }
    var linkingPerson by remember { mutableStateOf(false) }
    var renamingPerson by remember { mutableStateOf(false) }

    val d = details
    val ownId = session.userId
    // The chat-list view of this room, for DM partner and bridge detection.
    val summary = d?.let { info ->
        RoomSummary(
            roomId = info.roomId, name = info.name, avatarUrl = info.avatarUrl, isDirect = info.isDirect, isInvite = false,
            isFavourite = info.isFavourite, heroIds = info.heroes.map { it.userId },
            heroes = info.heroes, serviceMemberIds = info.serviceMemberIds,
            lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = null,
            unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false,
            joinedMembers = info.joinedMembers,
        )
    }
    // For a DM: the other human, ignoring bridge bots.
    val partnerId = summary?.dmPartner?.userId
    val person = people.personForRoom(roomId) ?: partnerId?.let { people.personForUser(it) }
    val network = person?.identities?.firstOrNull { roomId in it.roomIds }?.network
        ?: summary?.let { Network.forRoom(it, ownId) }
    // A linked contact's rooms open as one chat, so they switch together.
    val prefs by remember { AppPrefs.get(context) }.state.collectAsStateWithLifecycle()
    val chatRooms = if (prefs.mergeContactsInChatList) setOf(roomId) + person?.roomIds.orEmpty() else setOf(roomId)
    val autoTranslated by remember { AutoTranslateRooms.state(context) }.collectAsStateWithLifecycle()
    val roomScheduled = scheduled.count { it.roomId == roomId }

    viewing?.let { userId ->
        UserProfileSheet(
            session = session,
            userId = userId,
            onOpenRoom = {
                viewing = null
                onOpenRoom(it)
            },
            onDismiss = { viewing = null },
        )
    }
    if (managingPerson && person != null) {
        PersonSheet(
            person = person,
            contacts = people,
            onUnmerge = { p, userId -> session.contacts.unmerge(p, userId) },
            onMerge = { a, b -> session.contacts.merge(a, b) },
            onRename = session.contacts::rename,
            onDismiss = { managingPerson = false },
            startLinking = linkingPerson,
            onOpenRoom = {
                managingPerson = false
                onOpenRoom(it)
            },
        )
    }
    if (renamingPerson && person != null) {
        RenamePersonDialog(
            person,
            onRename = { runner.run("Couldn't rename") { session.contacts.rename(person, it) } },
            onDismiss = { renamingPerson = false },
        )
    }
    editing?.let { field ->
        var value by remember(field) { mutableStateOf(if (field == "name") d?.rawName.orEmpty() else d?.topic.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (field == "name") "Room name" else "Topic") },
            text = { OutlinedTextField(value, { value = it }, singleLine = field == "name", modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = {
                    editing = null
                    runner.run("Couldn't save") { if (field == "name") controller.setName(value) else controller.setTopic(value) }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
    if (pickingLevel) {
        AlertDialog(
            onDismissRequest = { pickingLevel = false },
            title = { Text("Notifications") },
            text = {
                Column {
                    NotificationLevel.entries.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = option == level, onClick = {
                                    pickingLevel = false
                                    runner.run("Couldn't change notifications") { controller.setNotificationLevel(option) }
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == level, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(option.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingLevel = false }) { Text("Close") } },
        )
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave ${d?.name ?: "this chat"}?") },
            text = {
                Text(
                    if (d?.isPublic == true) "You can rejoin later." else "You'll need a new invite to come back.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    runner.run("Couldn't leave", onSuccess = onLeft) { controller.leave() }
                }) { Text("Leave", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
        )
    }
    if (confirmEncrypt) {
        AlertDialog(
            onDismissRequest = { confirmEncrypt = false },
            title = { Text("Turn on encryption?") },
            text = { Text("Once on, encryption can't be turned off. Bots and bridges that can't do encryption will stop seeing new messages.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEncrypt = false
                    runner.run("Couldn't turn on encryption") { controller.enableEncryption() }
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { confirmEncrypt = false }) { Text("Cancel") } },
        )
    }
    if (inviting) {
        InviteDialog(session, onDismiss = { inviting = false }) { userIds ->
            inviting = false
            runner.run("Couldn't invite", onSuccess = { runner.toast("Invited ${userIds.size}") }) {
                userIds.forEach { controller.invite(it) }
                controller.loadMembers()
            }
        }
    }

    Scaffold(
        topBar = { DetailsTopBar(if (d?.isDirect == true) "Chat info" else "Room info", onBack) },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        if (d == null) {
            Column(Modifier.padding(padding).fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BadgedAvatar(person?.customName ?: d.name, d.avatarUrl, listOfNotNull(network) + (person?.networks ?: emptyList()), size = 96.dp)
                    Text(person?.customName ?: d.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    (partnerId ?: d.alias)?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EncryptionPill(d.isEncrypted)
                        network?.let { NetworkChip(it) }
                    }
                    d.topic?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ActionTile(
                        if (d.isFavourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        if (d.isFavourite) "Favourite" else "Favourite",
                        onClick = { runner.run("Couldn't update") { controller.setFavourite(!d.isFavourite) } },
                    )
                    ActionTile(
                        if (level == NotificationLevel.Mute) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                        if (level == NotificationLevel.Mute) "Unmute" else "Mute",
                        onClick = {
                            runner.run("Couldn't change notifications") {
                                controller.setNotificationLevel(if (level == NotificationLevel.Mute) NotificationLevel.Default else NotificationLevel.Mute)
                            }
                        },
                    )
                    if (!d.isDirect) ActionTile(Icons.Outlined.PersonAdd, "Invite", onClick = { inviting = true })
                    if (!d.isInvite) ActionTile(Icons.Outlined.AddToHomeScreen, "Home screen", onClick = {
                        val target = ChatShortcuts.Target(
                            roomId = roomId,
                            name = person?.name ?: d.name,
                            avatarUrl = person?.avatarUrl ?: d.avatarUrl,
                            network = network,
                            accountId = session.userId,
                        )
                        runner.run("Couldn't add to home screen") {
                            if (!ChatShortcuts.pin(context, session.media, target)) {
                                runner.toast("Your launcher doesn't support adding chats to the home screen")
                            }
                        }
                    })
                    ActionTile(Icons.Outlined.Share, "Copy link", onClick = {
                        runner.run("Couldn't get a link") {
                            val link = controller.permalink() ?: error("no link")
                            clipboard.setText(AnnotatedString(link))
                            runner.toast("Link copied")
                        }
                    })
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }

            if (!d.isInvite) {
                item {
                    SectionHeader("Media")
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ChatSection.entries.forEach { section ->
                            AssistChip(
                                onClick = { onSearch(section) },
                                label = { Text(section.label) },
                                leadingIcon = { Icon(section.icon, null, Modifier.size(18.dp)) },
                            )
                        }
                    }
                    SettingsRow(Icons.Outlined.Search, "Search this chat", onClick = { onSearch(null) })
                }
            }

            if (person != null) {
                item {
                    SectionHeader("Contact")
                    SettingsRow(
                        Icons.Outlined.Edit,
                        "Rename",
                        subtitle = person.customName?.let { "“$it” is your name for ${person.networkName}" } ?: "Only you see the name",
                        onClick = { renamingPerson = true },
                    )
                    SettingsRow(
                        Icons.Outlined.Link,
                        "Link contact",
                        subtitle = "Same person on another network? Show them as one",
                        onClick = {
                            linkingPerson = true
                            managingPerson = true
                        },
                    )
                    if (person.identities.size > 1) {
                        SettingsRow(
                            Icons.Outlined.People,
                            "${person.identities.size} linked accounts",
                            subtitle = person.networks.joinToString(" · ") { it.label },
                            onClick = {
                                linkingPerson = false
                                managingPerson = true
                            },
                        )
                    }
                }
            }

            item {
                SectionHeader("Settings")
                SettingsRow(Icons.Outlined.Notifications, "Notifications", level.label, onClick = { pickingLevel = true })
                if (!d.isInvite) SwitchRow(
                    Icons.Outlined.NotificationsPaused,
                    "Low priority",
                    if (d.isLowPriority) {
                        "Notifications arrive silently, in the Silent section"
                    } else {
                        "Notify silently, without a sound or pop-up"
                    },
                    checked = d.isLowPriority,
                    onChange = { low ->
                        LowPriorityRooms.set(context, roomId, low)
                        runner.run("Couldn't update") { controller.setLowPriority(low) }
                    },
                )
                if (!d.isInvite) SwitchRow(
                    Icons.Outlined.Translate,
                    "Auto-translate",
                    "Translate messages in other languages as you read them, on this phone",
                    checked = chatRooms.any { it in autoTranslated },
                    onChange = { AutoTranslateRooms.set(context, chatRooms, it) },
                )
                SettingsRow(
                    Icons.Outlined.Schedule,
                    "Scheduled messages",
                    if (roomScheduled == 0) "None waiting" else "$roomScheduled waiting to send",
                    onClick = onOpenScheduled,
                )
                if (!d.isDirect) {
                    SettingsRow(Icons.Outlined.Edit, "Room name", d.rawName ?: "Not set", onClick = { editing = "name" })
                    SettingsRow(Icons.Outlined.Edit, "Topic", d.topic ?: "Not set", onClick = { editing = "topic" })
                }
                if (d.isEncrypted) {
                    SettingsRow(
                        Icons.Outlined.Lock,
                        "End-to-end encrypted",
                        if (network != null && network != Network.Matrix) {
                            "Encrypted between you and your bridge. ${network.label} handles its own encryption from there."
                        } else {
                            "Only people in this chat can read its messages."
                        },
                    )
                } else if (!d.isPublic) {
                    SettingsRow(Icons.Outlined.LockOpen, "Turn on encryption", "Messages here are not end-to-end encrypted", onClick = { confirmEncrypt = true })
                }
            }

            item { SectionHeader("People · ${d.joinedMembers}" + if (d.invitedMembers > 0) " (+${d.invitedMembers} invited)" else "") }
            items(members, key = { it.userId }) { member ->
                MemberRow(member, isMe = member.userId == ownId, network = people.personForUser(member.userId)?.identities?.firstOrNull { it.userId == member.userId }?.network) {
                    if (member.userId != ownId) viewing = member.userId
                }
            }

            item {
                HorizontalDivider(Modifier.padding(top = 8.dp))
                if (partnerId != null) {
                    val blocked = partnerId in ignored
                    SettingsRow(
                        Icons.Outlined.Block,
                        if (blocked) "Unblock" else "Block",
                        if (blocked) "You won't see their messages" else "Hide their messages and invites",
                        tint = MaterialTheme.colorScheme.error,
                        titleColor = MaterialTheme.colorScheme.error,
                        onClick = {
                            runner.run(if (blocked) "Couldn't unblock" else "Couldn't block") {
                                if (blocked) session.account.unignore(partnerId) else session.account.ignore(partnerId)
                            }
                        },
                    )
                }
                SettingsRow(
                    Icons.AutoMirrored.Outlined.ExitToApp,
                    if (d.isDirect) "Leave chat" else "Leave room",
                    tint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = { confirmLeave = true },
                )
                Spacer(Modifier.size(32.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailsTopBar(title: String, onBack: () -> Unit) {
    TopAppBar(
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
fun EncryptionPill(encrypted: Boolean) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (encrypted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (encrypted) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                null,
                Modifier.size(14.dp),
                tint = if (encrypted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                if (encrypted) " Encrypted" else " Not encrypted",
                style = MaterialTheme.typography.labelSmall,
                color = if (encrypted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun MemberRow(member: RoomMember, isMe: Boolean, network: Network?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(member.name, member.avatarUrl, listOfNotNull(network), size = 40.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                member.name + if (isMe) " (you)" else "",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                member.userId,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val tag = when {
            member.isInvited -> "Invited"
            member.isService -> "Bridge bot"
            member.role == MemberRole.Admin -> "Admin"
            member.role == MemberRole.Moderator -> "Moderator"
            else -> null
        }
        tag?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun InviteDialog(session: MatrixSession, onDismiss: () -> Unit, onInvite: (List<String>) -> Unit) {
    val picked = remember { mutableListOf<app.nectar.core.matrix.account.UserProfile>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invite people") },
        text = {
            Column(Modifier.size(width = 400.dp, height = 420.dp)) {
                app.nectar.ui.start.PeoplePicker(session, multiSelect = true, selection = picked, onPicked = {})
            }
        },
        confirmButton = { TextButton(onClick = { onInvite(picked.map { it.userId }) }) { Text("Invite") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

val NotificationLevel.label: String
    get() = when (this) {
        NotificationLevel.Default -> "Default"
        NotificationLevel.All -> "All messages"
        NotificationLevel.MentionsOnly -> "Mentions and keywords only"
        NotificationLevel.Mute -> "Mute"
    }
