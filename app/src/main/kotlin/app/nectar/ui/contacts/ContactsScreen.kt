package app.nectar.ui.contacts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.contacts.ContactDirectory
import app.nectar.core.matrix.contacts.Person
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.NetworkChip
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.rooms.EmptyState

/**
 * Everyone you chat with, one entry per human across WhatsApp, Signal,
 * Telegram and the rest. Tap to see and unmerge their accounts; long-press
 * (or "Select") to pick two or more and merge them.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ContactsScreen(
    contacts: ContactDirectory,
    onOpenRoom: (String) -> Unit,
) {
    val state by contacts.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var managing by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    var confirmMerge by remember { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    val runner = rememberActionRunner()
    val selecting = selected.isNotEmpty()

    val people = remember(state.people, query) {
        val q = query.trim()
        state.people
            .filter { p ->
                q.isEmpty() || p.name.contains(q, ignoreCase = true) ||
                    p.identities.any { it.userId.contains(q, ignoreCase = true) || it.network.label.contains(q, ignoreCase = true) } ||
                    p.identities.any { id -> id.identifiers.any { it.contains(q, ignoreCase = true) } }
            }
            .sortedBy { it.name.lowercase() }
    }

    managing?.let { key ->
        val person = state.person(key)
        if (person == null) {
            managing = null
        } else {
            PersonSheet(
                person = person,
                contacts = state,
                onUnmerge = { p, userId -> contacts.unmerge(p, userId) },
                onMerge = { a, b ->
                    contacts.merge(a, b)
                    managing = null
                },
                onDismiss = { managing = null },
                onOpenRoom = {
                    managing = null
                    onOpenRoom(it)
                },
            )
        }
    }
    if (reviewing) {
        SuggestionsSheet(
            suggestions = state.suggestions,
            onAccept = contacts::accept,
            onDismissSuggestion = contacts::dismiss,
            onDismiss = { reviewing = false },
        )
    }
    if (confirmMerge) {
        val chosen = selected.mapNotNull { state.person(it) }
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("Merge ${chosen.size} contacts?") },
            text = {
                Text(
                    "${chosen.joinToString(", ") { it.name }} will show as one person, with one row in your chat list. " +
                        "You can unmerge any account later.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    val first = chosen.firstOrNull() ?: return@TextButton
                    runner.run("Couldn't merge", onSuccess = {
                        selected = emptyList()
                        runner.toast("Merged into ${first.name}")
                    }) {
                        chosen.drop(1).forEach { contacts.merge(first, it) }
                    }
                }) { Text("Merge") }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
        )
    }
    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("How contact merging works") },
            text = {
                Text(
                    "Nectar groups the same person's accounts across bridges (WhatsApp, Signal, Telegram, Meta and more) " +
                        "into one contact. It merges automatically when bridges share a phone number or email, and suggests " +
                        "merges when names match.\n\nTo merge by hand: long-press a contact, pick the others, then tap Merge. " +
                        "To split one off: tap the contact, then Unmerge.\n\nMerges are stored in your Matrix account, " +
                        "so they follow you to other devices.",
                )
            },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Got it") } },
        )
    }

    Scaffold(
        topBar = {
            if (selecting) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { selected = emptyList() }) { Icon(Icons.Filled.Close, "Cancel selection") }
                    },
                    title = { Text("${selected.size} selected") },
                    actions = {
                        TextButton(onClick = { confirmMerge = true }, enabled = selected.size >= 2) { Text("Merge") }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text("Contacts", fontWeight = FontWeight.SemiBold) },
                    actions = {
                        TextButton(onClick = { showHelp = true }) { Text("How it works") }
                    },
                )
            }
        },
        floatingActionButton = {
            if (!selecting && state.people.size >= 2) {
                ExtendedFloatingActionButton(
                    onClick = { people.firstOrNull()?.let { selected = listOf(it.key) } },
                    icon = { Icon(Icons.Outlined.CallMerge, null) },
                    text = { Text("Merge contacts") },
                )
            }
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search name, number or network") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            if (selecting) {
                Text(
                    "Pick everyone who is the same person, then tap Merge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            if (state.suggestions.isNotEmpty() && !selecting) {
                Card(
                    onClick = { reviewing = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.People, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "${state.suggestions.size} suggested ${if (state.suggestions.size == 1) "merge" else "merges"}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { reviewing = true }) { Text("Review") }
                    }
                }
            }
            when {
                !state.loaded && state.people.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                people.isEmpty() -> EmptyState(
                    if (query.isBlank()) "No contacts yet" else "Nobody matches",
                    if (query.isBlank()) "People you have direct chats with show up here, grouped across networks." else null,
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(people, key = { it.key }) { person ->
                        val isSelected = person.key in selected
                        PersonRow(
                            person = person,
                            selecting = selecting,
                            selected = isSelected,
                            onClick = {
                                if (selecting) {
                                    selected = if (isSelected) selected - person.key else selected + person.key
                                } else {
                                    managing = person.key
                                }
                            },
                            onLongClick = {
                                selected = if (isSelected) selected - person.key else selected + person.key
                            },
                        )
                    }
                    item { Spacer(Modifier.size(88.dp)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun PersonRow(
    person: Person,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select to merge")
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = if (selected) "Selected" else "Not selected",
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            )
            Spacer(Modifier.width(12.dp))
        }
        BadgedAvatar(person.name, person.avatarUrl, person.networks, size = 48.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    person.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (person.identities.size > 1) {
                    Text(
                        "  ${person.identities.size} accounts",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                person.networks.forEach { NetworkChip(it) }
            }
        }
    }
}
