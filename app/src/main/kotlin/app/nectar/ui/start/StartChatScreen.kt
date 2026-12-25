package app.nectar.ui.start

import app.nectar.ui.components.readableWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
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
import app.nectar.core.matrix.account.UserProfile
import app.nectar.core.matrix.contacts.Network
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.media.Avatar
import kotlinx.coroutines.delay

private enum class Mode { Pick, Group, Join }

/**
 * New chat: find someone (your contacts first, then the server's user
 * directory) and open or create a DM, or create a group, or join by address.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StartChatScreen(session: MatrixSession, onBack: () -> Unit, onOpenRoom: (String) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(Mode.Pick) }
    val runner = rememberActionRunner()
    var busy by remember { mutableStateOf(false) }
    BackHandler(mode != Mode.Pick) { mode = Mode.Pick }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (mode == Mode.Pick) onBack() else mode = Mode.Pick }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                title = {
                    Text(
                        when (mode) {
                            Mode.Pick -> "New chat"
                            Mode.Group -> "New group"
                            Mode.Join -> "Join a room"
                        },
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
        modifier = Modifier.imePadding(),
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().readableWidth()) {
            if (busy) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                }
            }
            when (mode) {
                Mode.Pick -> PeoplePicker(
                    session = session,
                    multiSelect = false,
                    header = {
                        SettingsRow(Icons.Outlined.GroupAdd, "New group", "Create a room and invite people", onClick = { mode = Mode.Group })
                        SettingsRow(Icons.Outlined.Link, "Join a room", "By address, like #room:server", onClick = { mode = Mode.Join })
                        HorizontalDivider()
                    },
                    onPicked = { users ->
                        val user = users.single()
                        busy = true
                        runner.run("Couldn't start the chat") {
                            try {
                                onOpenRoom(session.startDirectChat(user.userId))
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
                Mode.Group -> CreateGroup(session, enabled = !busy) { name, topic, invites, encrypted ->
                    busy = true
                    runner.run("Couldn't create the group") {
                        try {
                            onOpenRoom(session.createGroup(name, topic, invites.map { it.userId }, encrypted))
                        } finally {
                            busy = false
                        }
                    }
                }
                Mode.Join -> JoinRoom(enabled = !busy) { address ->
                    busy = true
                    runner.run("Couldn't join") {
                        try {
                            onOpenRoom(session.joinRoom(address))
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
    }
}

/**
 * Search box over your merged contacts and the homeserver user directory.
 * With [multiSelect], picks build up as chips and [onPicked] fires from the
 * caller's own button via [selection].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PeoplePicker(
    session: MatrixSession,
    multiSelect: Boolean,
    header: @Composable () -> Unit = {},
    selection: MutableList<UserProfile>? = null,
    onPicked: (List<UserProfile>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val contacts by session.contacts.state.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf(selection?.toList() ?: emptyList()) }

    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(300)
        searching = true
        results = session.account.searchUsers(q)
        searching = false
    }

    // Your own contacts first: Matrix ids from merged people whose names match.
    val local = remember(contacts, query) {
        val q = query.trim()
        contacts.people
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.networkName.contains(q, ignoreCase = true) || it.userIds.any { id -> id.contains(q, ignoreCase = true) } }
            .flatMap { p -> p.identities.map { UserProfile(it.userId, p.customName ?: it.displayName ?: p.name, it.avatarUrl ?: p.avatarUrl) to it.network } }
            .take(50)
    }
    val networkOf = remember(contacts) { { id: String -> contacts.personForUser(id)?.identities?.firstOrNull { it.userId == id }?.network } }

    fun pick(user: UserProfile) {
        if (!multiSelect) {
            onPicked(listOf(user))
            return
        }
        chosen = if (chosen.any { it.userId == user.userId }) chosen.filterNot { it.userId == user.userId } else chosen + user
        selection?.apply {
            clear()
            addAll(chosen)
        }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Name or @user:server") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (multiSelect && chosen.isNotEmpty()) {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                chosen.forEach { u ->
                    InputChip(
                        selected = true,
                        onClick = { pick(u) },
                        label = { Text(u.name, maxLines = 1) },
                        avatar = { Avatar(u.name, u.avatarUrl, size = 24.dp) },
                        trailingIcon = { Icon(Icons.Filled.Close, "Remove", Modifier.size(16.dp)) },
                    )
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item { header() }
            if (local.isNotEmpty()) {
                item { Label("Your contacts") }
                items(local, key = { "c:" + it.first.userId }) { (user, network) ->
                    UserRow(user, listOf(network), selected = chosen.any { it.userId == user.userId }, onClick = { pick(user) })
                }
            }
            val remote = results.filter { r -> local.none { it.first.userId == r.userId } }
            if (remote.isNotEmpty() || searching) {
                item { Label(if (searching) "Searching…" else "On Matrix") }
                items(remote, key = { "r:" + it.userId }) { user ->
                    UserRow(user, listOfNotNull(networkOf(user.userId)), selected = chosen.any { it.userId == user.userId }, onClick = { pick(user) })
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun UserRow(user: UserProfile, networks: List<Network>, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BadgedAvatar(user.name, user.avatarUrl, networks, size = 40.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(user.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                user.userId,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(Icons.Filled.CheckCircle, "Selected", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CreateGroup(
    session: MatrixSession,
    enabled: Boolean,
    onCreate: (name: String, topic: String?, invites: List<UserProfile>, encrypted: Boolean) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var topic by rememberSaveable { mutableStateOf("") }
    var encrypted by rememberSaveable { mutableStateOf(true) }
    val invites = remember { mutableListOf<UserProfile>() }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Group name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(topic, { topic = it }, label = { Text("Topic (optional)") }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("End-to-end encrypted", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Can't be turned off later. Some bridges and bots can't read encrypted rooms.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(encrypted, { encrypted = it })
            }
            Button(
                onClick = { onCreate(name, topic.ifBlank { null }, invites.toList(), encrypted) },
                enabled = enabled && name.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Create group") }
            Text("Invite people", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        PeoplePicker(session, multiSelect = true, selection = invites, onPicked = {})
    }
}

@Composable
private fun JoinRoom(enabled: Boolean, onJoin: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            address,
            { address = it },
            label = { Text("Room address") },
            placeholder = { Text("#room:server.org") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(
                onClick = { onJoin(address.trim().removePrefix("https://matrix.to/#/")) },
                enabled = enabled && (address.trim().startsWith("#") || address.trim().startsWith("!") || address.contains("matrix.to")),
            ) { Text("Join") }
        }
    }
}
