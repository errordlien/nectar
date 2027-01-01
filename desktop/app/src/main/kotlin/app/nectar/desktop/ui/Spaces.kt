package app.nectar.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.spaces.JoinableRoom
import app.nectar.core.matrix.spaces.Space
import app.nectar.core.matrix.spaces.SpaceTree
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Runs [action] and hands what went wrong to [onError]. */
private fun CoroutineScope.attempt(failure: String, onError: (String?) -> Unit, action: suspend () -> Unit) = launch {
    onError(null)
    try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onError("$failure: ${e.message ?: e}")
    }
}

/**
 * The spaces on the rail, below the networks. The open one shows its
 * sub-spaces under it, smaller.
 */
@Composable
internal fun SpaceRailButtons(
    session: MatrixSession,
    spaces: List<Space>,
    invites: List<RoomSummary>,
    selected: Space?,
    /** Unread chats, by space id. */
    counts: Map<String, Int>,
    onSelect: (Space) -> Unit,
    onOpenInvite: (RoomSummary) -> Unit,
    onNew: () -> Unit,
) {
    spaces.forEach { space ->
        RailButton(
            label = space.name + if (space.fromBridge) "  (from a bridge)" else "",
            selected = selected?.id == space.id,
            count = counts[space.id]?.let { RailCount(it, 0) },
            onClick = { onSelect(space) },
        ) { shape -> SpaceIcon(session, space.name, space.avatarUrl, shape) }
        if (selected != null && (selected.id == space.id || space.subspaces.any { it.id == selected.id })) {
            space.subspaces.forEach { sub ->
                RailTooltip(sub.name) {
                    val picked = selected.id == sub.id
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(if (picked) 10.dp else 18.dp)).clickable { onSelect(sub) },
                        contentAlignment = Alignment.Center,
                    ) { Avatar(sub.name, sub.avatarUrl, session.media, size = if (picked) 36.dp else 30.dp) }
                }
            }
        }
    }
    invites.forEach { invite ->
        RailButton(
            label = "Invitation: ${invite.name}",
            selected = false,
            count = RailCount(1, 0),
            onClick = { onOpenInvite(invite) },
        ) { shape -> SpaceIcon(session, invite.name, invite.avatarUrl, shape) }
    }
    ToolButton(Icons.Default.Add, "New space", onNew)
}

@Composable
private fun SpaceIcon(session: MatrixSession, name: String, avatarUrl: String?, shape: RoundedCornerShape) {
    Surface(shape = shape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(48.dp)) {
        Avatar(name, avatarUrl, session.media, size = 48.dp)
    }
}

@Composable
internal fun SpaceInviteDialog(session: MatrixSession, invite: RoomSummary, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun answer(join: Boolean) {
        busy = true
        scope.attempt(if (join) "Couldn't join" else "Couldn't decline", { error = it }) {
            try {
                session.roomController(invite.roomId).use { if (join) it.join() else it.leave() }
            } finally {
                busy = false
            }
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join ${invite.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You're invited to this space, a group of chats.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(onClick = { answer(true) }, enabled = !busy) { Text("Join") } },
        dismissButton = { TextButton(onClick = { answer(false) }, enabled = !busy) { Text("Decline") } },
    )
}

/** Names a space that's made inside [parent], if given. */
@Composable
internal fun NewSpaceDialog(session: MatrixSession, parent: Space?, onCreated: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (parent == null) "New space" else "New space in ${parent.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (parent == null) Text("Group chats from any network, such as family, work or a club.")
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    scope.attempt("Couldn't make the space", { error = it }) {
                        try {
                            val id = session.spaces.create(name, parent?.id)
                            session.spaces.awaitSpace(id)
                            onCreated(id)
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "Creating…" else "Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } },
    )
}

/** One space: its name, which chats are in it, sub-spaces, and chats in it you could join. */
@Composable
internal fun SpaceDialog(
    session: MatrixSession,
    spaceId: String,
    /** Every chat, whatever the chat list is narrowed to. */
    chats: List<ChatListItem>,
    onShowEveryChat: (Boolean) -> Unit,
    onNewInside: (Space) -> Unit,
    onDismiss: () -> Unit,
) {
    val state by session.spaces.state.collectAsState()
    val space = SpaceTree.find(state.spaces, spaceId)
    DisposableEffect(Unit) {
        onShowEveryChat(true)
        onDispose { onShowEveryChat(false) }
    }
    if (space == null) {
        // Left, here or on another device.
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var name by remember(space.name) { mutableStateOf(space.name) }
    var query by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }
    val isTop = SpaceTree.parentOf(state.spaces, spaceId) == null
    // What was in it when this opened stays on top, so a row doesn't jump away when it's ticked.
    val first = remember(spaceId) { space.roomIds }
    val shown = remember(chats, first, query, space.canEdit) {
        chats
            .filter { item -> !item.primary.isInvite && (space.canEdit || SpaceTree.holds(space, item)) }
            .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
            .sortedByDescending { item -> item.rooms.any { it.roomId in first } }
    }
    var joinable by remember(spaceId) { mutableStateOf<List<JoinableRoom>>(emptyList()) }
    LaunchedEffect(spaceId, space.fromBridge) {
        // A bridge's chats are made by the bridge; you join them by using the network.
        if (space.fromBridge) return@LaunchedEffect
        try {
            joinable = session.spaces.joinable(spaceId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline: the rest of the dialog still works.
        }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave ${space.name}?") },
            text = { Text("You stay in all its chats; only the group goes. If nobody else is in this space, you can't get it back.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    scope.attempt("Couldn't leave", { error = it }) { session.spaces.leave(spaceId) }
                }) { Text("Leave", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(space.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (space.fromBridge) {
                    Text("Your bridge keeps this space, so what's in it can't be changed here.")
                } else if (space.canEdit) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(
                            enabled = name.isNotBlank() && name.trim() != space.name,
                            onClick = { scope.attempt("Couldn't rename it", { error = it }) { session.spaces.rename(spaceId, name) } },
                        ) { Text("Save") }
                    }
                    OutlinedTextField(query, { query = it }, placeholder = { Text("Find a chat to add") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                    if (joinable.isNotEmpty()) {
                        item { Text("You can join", style = MaterialTheme.typography.titleSmall) }
                        items(joinable, key = { "join:${it.roomId}" }) { room ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Avatar(room.name, room.avatarUrl, session.media, size = 32.dp)
                                Text(room.name + if (room.isSpace) " (space)" else "", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                OutlinedButton(onClick = {
                                    scope.attempt("Couldn't join ${room.name}", { error = it }) {
                                        session.spaces.join(room)
                                        joinable = joinable - room
                                    }
                                }) { Text("Join") }
                            }
                        }
                        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
                    }
                    if (shown.isEmpty()) item { Hint(if (query.isBlank()) "No chats in this space." else "No chats match.") }
                    items(shown, key = { "chat:${it.key}" }) { item ->
                        val inside = SpaceTree.holds(space, item)
                        fun set(now: Boolean) = scope.attempt("Couldn't change ${space.name}", { error = it }) { session.spaces.setHolds(spaceId, item, now) }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = space.canEdit) { set(!inside) }.padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Avatar(item.name, item.avatarUrl, session.media, size = 32.dp)
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (space.canEdit) Checkbox(checked = inside, onCheckedChange = { set(it) }) else Box(Modifier.size(40.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            // Spaces nest two deep.
            if (space.canEdit && isTop) TextButton(onClick = { onNewInside(space) }) { Text("New space inside") }
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = { confirmLeave = true }) { Text("Leave", color = MaterialTheme.colorScheme.error) } },
    )
}

/** Ticks which of your spaces [item] is in, in a chat row's right-click menu or the chat's header. */
@Composable
internal fun ChatSpacesDialog(session: MatrixSession, item: ChatListItem, onNew: () -> Unit, onDismiss: () -> Unit) {
    val state by session.spaces.state.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val choices = remember(state) { state.spaces.flatMap { top -> listOf(top to null) + top.subspaces.map { it to top } }.filter { it.first.canEdit } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spaces with ${item.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (choices.isEmpty()) Text("You have no spaces yet.")
                LazyColumn(Modifier.fillMaxWidth().height((choices.size * 44).coerceAtMost(320).dp)) {
                    items(choices, key = { it.first.id }) { (space, parent) ->
                        val inside = SpaceTree.holds(space, item)
                        fun set(now: Boolean) = scope.attempt("Couldn't change ${space.name}", { error = it }) { session.spaces.setHolds(space.id, item, now) }
                        Row(
                            Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp)).clickable { set(!inside) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = inside, onCheckedChange = { set(it) })
                            Text(if (parent == null) space.name else "${parent.name} › ${space.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = onNew) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                Text("New space")
            }
        },
    )
}
