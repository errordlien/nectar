package app.nectar.ui.spaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.spaces.Space
import app.nectar.core.matrix.spaces.SpaceTree
import app.nectar.ui.components.ActionRunner
import app.nectar.ui.components.ScrollingSheet
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.media.Avatar

/** Opens the list of spaces. Highlighted while the chat list shows just one. */
@Composable
fun SpaceChip(space: Space?, invites: Int, onClick: () -> Unit) {
    FilterChip(
        selected = space != null,
        onClick = onClick,
        label = { Text(space?.name ?: "Spaces", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Workspaces, contentDescription = "Space", Modifier.size(18.dp)) },
        trailingIcon = {
            if (invites > 0) Badge { Text(invites.toString()) } else Icon(Icons.Filled.ArrowDropDown, contentDescription = null, Modifier.size(18.dp))
        },
    )
}

/** Every space with its sub-spaces, to show one in the chat list, change it or make a new one. */
@Composable
fun SpacesSheet(
    session: MatrixSession,
    /** The whole chat list, for the unread counts. */
    chats: List<ChatListItem>,
    selectedId: String?,
    runner: ActionRunner,
    onPick: (Space?) -> Unit,
    onManage: (Space) -> Unit,
    onNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by session.spaces.state.collectAsStateWithLifecycle()
    val invites by session.rooms.spaceInvites.collectAsStateWithLifecycle()
    ScrollingSheet(onDismiss) {
        SpaceRow(
            icon = { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null, Modifier.size(24.dp)) },
            name = "All chats",
            selected = selectedId == null,
            unread = 0,
            onClick = { onPick(null) },
        )
        invites.forEach { invite -> SpaceInviteRow(invite, session, runner) }
        val (bridged, own) = state.spaces.partition { it.fromBridge }
        own.forEach { SpaceWithSubspaces(it, chats, selectedId, onPick, onManage) }
        SettingsRow(
            Icons.Outlined.Add,
            "New space",
            subtitle = if (own.isEmpty()) "Group chats from any network, such as family, work or a club" else null,
            onClick = onNew,
        )
        if (bridged.isNotEmpty()) {
            SectionHeader("From your bridges")
            bridged.forEach { SpaceWithSubspaces(it, chats, selectedId, onPick, onManage) }
        }
        Spacer(Modifier.size(24.dp))
    }
}

@Composable
private fun SpaceWithSubspaces(
    space: Space,
    chats: List<ChatListItem>,
    selectedId: String?,
    onPick: (Space) -> Unit,
    onManage: (Space) -> Unit,
    indent: Dp = 0.dp,
) {
    SpaceRow(
        icon = { Avatar(space.name, space.avatarUrl, size = 32.dp) },
        name = space.name,
        selected = selectedId == space.id,
        unread = remember(chats, space) { SpaceTree.unread(chats, space) },
        onClick = { onPick(space) },
        onManage = { onManage(space) },
        indent = indent,
    )
    space.subspaces.forEach { SpaceWithSubspaces(it, chats, selectedId, onPick, onManage, indent + 28.dp) }
}

@Composable
private fun SpaceRow(
    icon: @Composable () -> Unit,
    name: String,
    selected: Boolean,
    unread: Int,
    onClick: () -> Unit,
    onManage: (() -> Unit)? = null,
    indent: Dp = 0.dp,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 24.dp + indent, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) Icon(Icons.Filled.Check, contentDescription = "Shown now", tint = MaterialTheme.colorScheme.primary)
        if (unread > 0) Badge(Modifier.padding(start = 8.dp), containerColor = MaterialTheme.colorScheme.primary) { Text(if (unread > 99) "99+" else unread.toString()) }
        if (onManage != null) {
            IconButton(onClick = onManage) { Icon(Icons.Outlined.Settings, contentDescription = "Space settings for $name") }
        } else {
            Spacer(Modifier.size(48.dp))
        }
    }
}

@Composable
private fun SpaceInviteRow(invite: RoomSummary, session: MatrixSession, runner: ActionRunner) {
    var busy by remember(invite.roomId) { mutableStateOf(false) }
    fun answer(join: Boolean) {
        busy = true
        runner.run(if (join) "Couldn't join ${invite.name}" else "Couldn't decline") {
            try {
                session.roomController(invite.roomId).use { if (join) it.join() else it.leave() }
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(invite.name, invite.avatarUrl, size = 32.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(invite.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Text("You're invited to this space", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { answer(true) }, enabled = !busy) { Text("Join") }
            OutlinedButton(onClick = { answer(false) }, enabled = !busy) { Text("Decline") }
        }
    }
}

/** Asks for a space's name. Stays open, with what was typed, if [onSave] fails. */
@Composable
fun SpaceNameDialog(title: String, confirm: String, initial: String = "", onSave: suspend (String) -> Unit, onDismiss: () -> Unit, runner: ActionRunner) {
    var name by rememberSaveable { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    runner.run("Couldn't save the space", onSuccess = onDismiss) {
                        try {
                            onSave(name.trim())
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "Saving…" else confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } },
    )
}

/** Which of your spaces [item] is in. A linked person goes in or out with all their chats. */
@Composable
fun ChatSpacesSheet(item: ChatListItem, session: MatrixSession, runner: ActionRunner, onNew: () -> Unit, onDismiss: () -> Unit) {
    val state by session.spaces.state.collectAsStateWithLifecycle()
    val choices = remember(state) { state.spaces.flatMap { top -> listOf(top to null) + top.subspaces.map { it to top } }.filter { it.first.canEdit } }
    fun set(space: Space, inside: Boolean) = runner.run("Couldn't change ${space.name}") { session.spaces.setHolds(space.id, item, inside) }
    ScrollingSheet(onDismiss) {
        SectionHeader("Spaces with ${item.name}")
        choices.forEach { (space, parent) ->
            val checked = SpaceTree.holds(space, item)
            SettingsRow(
                icon = null,
                title = space.name,
                subtitle = parent?.let { "In ${it.name}" },
                onClick = { set(space, !checked) },
            ) { Checkbox(checked = checked, onCheckedChange = { set(space, it) }) }
        }
        SettingsRow(Icons.Outlined.Add, "New space", subtitle = "With this chat in it", onClick = onNew)
        Spacer(Modifier.size(24.dp))
    }
}
