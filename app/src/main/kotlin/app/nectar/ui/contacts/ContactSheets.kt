package app.nectar.ui.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.ContactNames
import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.MergeSuggestion
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import app.nectar.ui.media.Avatar
import app.nectar.ui.shared.formatListTimestamp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** Small "WhatsApp · Signal" line under a merged person's name. */
fun networksLabel(networks: List<Network>): String = networks.joinToString(" · ") { it.label }

/**
 * Tapping a person with chats on several networks: pick which one to open.
 * Most recent first, so the default is where you last talked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkPickerSheet(
    item: ChatListItem,
    onOpenRoom: (String) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(item.name, item.avatarUrl, size = 40.dp)
                Spacer(Modifier.width(16.dp))
                Text(item.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onManage) { Text("Linked accounts") }
            }
            item.rooms.forEach { room ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenRoom(room.roomId) }
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.network(room.roomId)?.label ?: room.name, style = MaterialTheme.typography.titleMedium)
                        room.lastMessage?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        room.lastMessageTimestampMillis?.let {
                            Text(formatListTimestamp(it), style = MaterialTheme.typography.labelSmall)
                        }
                        if (room.unreadMessages > 0) {
                            Text(
                                "${room.unreadMessages} new",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * One person's accounts across networks, with "Unlink" per account and
 * "Link another contact…" to pull in someone Nectar didn't match.
 * [startLinking] opens straight on the contact picker, for the "Link
 * contact" shortcuts on the chat list, chat info and profiles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonSheet(
    person: Person,
    contacts: ContactsState,
    onUnmerge: suspend (Person, String) -> Unit,
    onMerge: suspend (Person, Person) -> Unit,
    onRename: suspend (Person, String?) -> Unit,
    onDismiss: () -> Unit,
    /** Opens a chat with one of this person's accounts; null hides the buttons. */
    onOpenRoom: ((String) -> Unit)? = null,
    startLinking: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(startLinking) }
    var renaming by remember { mutableStateOf(false) }
    fun run(action: suspend () -> Unit) {
        scope.launch {
            error = try {
                action()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save: ${e.message ?: "server error"}"
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(person.name, person.avatarUrl, size = 48.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(person.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        networksLabel(person.networks),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, "Rename") }
            }
            HorizontalDivider()
            person.identities.forEach { identity ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    app.nectar.ui.components.NetworkBadge(identity.network, size = 24.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${identity.network.label}: ${identity.displayName ?: identity.userId}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        val detail = (identity.identifiers.map { it.substringAfter(':') } + identity.userId).distinct()
                        Text(
                            detail.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val room = identity.roomIds.firstOrNull()
                    if (onOpenRoom != null && room != null) {
                        TextButton(onClick = { onOpenRoom(room) }) { Text("Chat") }
                    }
                    if (person.identities.size > 1) {
                        TextButton(onClick = { run { onUnmerge(person, identity.userId) } }) { Text("Unlink") }
                    }
                }
            }
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp))
            }
            OutlinedButton(
                onClick = { picking = true },
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Link another contact…")
            }
            Text(
                "Linked accounts show as one person with one row in your chat list. " +
                    "Links sync to your other devices through your homeserver.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }

    if (renaming) {
        RenamePersonDialog(person, onRename = { run { onRename(person, it) } }, onDismiss = { renaming = false })
    }
    if (picking) {
        LinkContactDialog(
            exclude = person,
            people = contacts.people,
            onPick = { other ->
                picking = false
                run { onMerge(person, other) }
            },
            // Opened only to link: cancelling the picker closes the lot.
            onDismiss = { if (startLinking) onDismiss() else picking = false },
        )
    }
}

/** Your own name for [person], shown everywhere in Nectar. [onRename] gets null to go back to their network's name. */
@Composable
fun RenamePersonDialog(person: Person, onRename: (String?) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(person.key) { mutableStateOf(person.name) }
    fun save(value: String?) {
        onDismiss()
        onRename(value)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ContactNames.MAX_NAME_LENGTH) },
                    label = { Text("Name") },
                    placeholder = { Text(person.networkName) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Only you see this name. It syncs to your other devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (person.customName != null) {
                    TextButton(onClick = { save(null) }) { Text("Use “${person.networkName}” again") }
                }
            }
        },
        // Saving the name as it was isn't a choice of name.
        confirmButton = { TextButton(onClick = { if (name.trim() == person.name) onDismiss() else save(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Pick the contact that is the same person as [exclude]. */
@Composable
fun LinkContactDialog(
    exclude: Person,
    people: List<Person>,
    onPick: (Person) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val candidates = remember(people, query, exclude.key) {
        val q = query.trim()
        // Any contact can be merged with any other, whatever network: match on
        // name, Matrix id or network so two plain Matrix users are easy to find.
        people.filter { p ->
            p.key != exclude.key && (
                q.isEmpty() ||
                    p.name.contains(q, ignoreCase = true) || p.networkName.contains(q, ignoreCase = true) ||
                    p.identities.any { it.userId.contains(q, ignoreCase = true) || it.network.label.contains(q, ignoreCase = true) }
                )
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link ${exclude.name} with…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Pick the same person on another network.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Name, @user:server or network") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(candidates, key = { it.key }) { person ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(person) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(person.name, person.avatarUrl, size = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(person.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    networksLabel(person.networks),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (candidates.isEmpty()) Text("No other contacts loaded yet.")
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Review "might be the same person" suggestions one by one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuggestionsSheet(
    suggestions: List<MergeSuggestion>,
    onAccept: suspend (MergeSuggestion) -> Unit,
    onDismissSuggestion: suspend (MergeSuggestion) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    fun run(s: MergeSuggestion, action: suspend (MergeSuggestion) -> Unit) {
        busy = s.id
        scope.launch {
            error = try {
                action(s)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save: ${e.message ?: "server error"}"
            } finally {
                busy = null
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            "Same person?",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 24.dp)) }
        if (suggestions.isEmpty()) {
            Text("Nothing left to review.", modifier = Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.padding(bottom = 24.dp)) {
            items(suggestions, key = { it.id }) { s ->
                Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                    SuggestionSide(s.first)
                    SuggestionSide(s.second)
                    Text(
                        when (s.reason) {
                            MergeSuggestion.Reason.SameName -> "Same name on different networks"
                            MergeSuggestion.Reason.PhoneNumberName -> "Named after the other's phone number"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { run(s, onAccept) }, enabled = busy == null) { Text("Link") }
                        TextButton(onClick = { run(s, onDismissSuggestion) }, enabled = busy == null) { Text("Not the same") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun SuggestionSide(person: Person) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(person.name, person.avatarUrl, size = 32.dp)
        Spacer(Modifier.width(12.dp))
        Text(person.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AssistChip(onClick = {}, label = { Text(networksLabel(person.networks)) }, enabled = false)
    }
}
