package app.nectar.ui.spaces

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.spaces.JoinableRoom
import app.nectar.core.matrix.spaces.SpaceTree
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.readableWidth
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.media.Avatar
import app.nectar.ui.rooms.itemNetworks
import kotlin.coroutines.cancellation.CancellationException

/** One space: its name and sub-spaces, which chats are in it, and chats in it you could join. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpaceScreen(
    session: MatrixSession,
    spaceId: String,
    mergeContacts: Boolean,
    onOpenSpace: (String) -> Unit,
    onOpenRoom: (String) -> Unit,
    onBack: () -> Unit,
) {
    val state by session.spaces.state.collectAsStateWithLifecycle()
    val space = SpaceTree.find(state.spaces, spaceId)
    val parent = SpaceTree.parentOf(state.spaces, spaceId)
    /** It was here, so if it goes it has been left, here or on another device. One just made takes a moment to be listed. */
    var seen by rememberSaveable { mutableStateOf(false) }
    if (space == null) {
        LaunchedEffect(spaceId) { if ((seen && state.loaded) || session.spaces.awaitSpace(spaceId) == null) onBack() }
        return
    }
    LaunchedEffect(Unit) { seen = true }
    val runner = rememberActionRunner()
    // Every chat to choose from, whatever the chat list was narrowed to; it narrows itself again when it's back.
    LaunchedEffect(session) {
        session.rooms.setFilter(RoomFilter.All, "")
        session.rooms.setLoadAll(true)
    }
    val rooms by session.rooms.state.collectAsStateWithLifecycle()
    val people by session.contacts.state.collectAsStateWithLifecycle()
    val chats = remember(rooms.rooms, people, mergeContacts) {
        ChatListGrouping.group(rooms.rooms.filter { !it.isInvite }, people, mergeContacts)
    }
    var query by rememberSaveable { mutableStateOf("") }
    // What was in it when the screen opened stays on top, so a row doesn't jump away when it's ticked.
    val first = remember(spaceId, rooms.loaded) { space.roomIds }
    val shown = remember(chats, first, query, space.canEdit) {
        chats
            .filter { space.canEdit || SpaceTree.holds(space, it) }
            .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
            .sortedByDescending { item -> item.rooms.any { it.roomId in first } }
    }

    var joinable by remember(spaceId) { mutableStateOf<List<JoinableRoom>>(emptyList()) }
    /** Joined from here, until the list is asked for again. */
    var joined by remember(spaceId) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(spaceId, space.fromBridge) {
        // A bridge's chats are made by the bridge; you join them by using the network.
        if (space.fromBridge) return@LaunchedEffect
        try {
            joinable = session.spaces.joinable(spaceId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: the rest of the screen still works.
        }
    }

    var renaming by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    if (renaming) {
        SpaceNameDialog("Rename space", "Save", space.name, { session.spaces.rename(spaceId, it) }, { renaming = false }, runner)
    }
    if (adding) {
        SpaceNameDialog("New space in ${space.name}", "Create", "", { session.spaces.create(it, spaceId) }, { adding = false }, runner)
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave ${space.name}?") },
            text = { Text("You stay in all its chats; only the group goes. If nobody else is in this space, you can't get it back.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    runner.run("Couldn't leave") { session.spaces.leave(spaceId) }
                }) { Text("Leave", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(space.name, space.avatarUrl, size = 32.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(space.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            parent?.let { Text("In ${it.name}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                },
                actions = { if (space.canEdit) IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, "Rename") } },
            )
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            if (space.fromBridge) {
                item {
                    Text(
                        "Your bridge keeps this space, so what's in it can't be changed here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            }
            items(space.subspaces, key = { it.id }) { sub ->
                SettingsRow(Icons.Outlined.Workspaces, sub.name, countLabel(sub.allRoomIds.size), onClick = { onOpenSpace(sub.id) })
            }
            // Spaces nest two deep.
            if (space.canEdit && parent == null) {
                item { SettingsRow(Icons.Outlined.Add, "New space inside this one", onClick = { adding = true }) }
            }
            val open = joinable.filter { it.roomId !in joined }
            if (open.isNotEmpty()) {
                item { SectionHeader("You can join") }
                items(open, key = { "join:${it.roomId}" }) { room ->
                    JoinRow(room) {
                        runner.run("Couldn't join ${room.name}", onSuccess = { if (!room.isSpace) onOpenRoom(room.roomId) }) {
                            session.spaces.join(room)
                            joined = joined + room.roomId
                        }
                    }
                }
            }
            item {
                SectionHeader(if (space.canEdit) "Chats in this space" else "Chats")
                if (space.canEdit) {
                    OutlinedTextField(
                        query,
                        { query = it },
                        placeholder = { Text("Find a chat to add") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            }
            items(shown, key = { "chat:${it.key}" }) { item ->
                val inside = SpaceTree.holds(space, item)
                fun set(now: Boolean) = runner.run("Couldn't change ${space.name}") { session.spaces.setHolds(spaceId, item, now) }
                ChatChoice(
                    item,
                    session.userId,
                    onClick = { if (space.canEdit) set(!inside) else onOpenRoom(item.primary.roomId) },
                    trailing = if (space.canEdit) ({ Checkbox(checked = inside, onCheckedChange = { set(it) }) }) else null,
                )
            }
            item {
                SettingsRow(
                    Icons.AutoMirrored.Outlined.ExitToApp,
                    "Leave this space",
                    tint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = { confirmLeave = true },
                )
                Spacer(Modifier.size(32.dp))
            }
        }
    }
}

private fun countLabel(chats: Int) = if (chats == 1) "1 chat" else "$chats chats"

@Composable
private fun JoinRow(room: JoinableRoom, onJoin: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Avatar(room.name, room.avatarUrl, size = 40.dp)
        Column(Modifier.weight(1f)) {
            Text(room.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(if (room.isSpace) "Space" else null, if (room.members == 1L) "1 member" else "${room.members} members", room.topic).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(onClick = onJoin) { Text("Join") }
    }
}

@Composable
private fun ChatChoice(item: ChatListItem, ownUserId: String, onClick: () -> Unit, trailing: (@Composable () -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BadgedAvatar(item.name, item.avatarUrl, itemNetworks(item, ownUserId), size = 40.dp)
        Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}
