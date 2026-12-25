package app.nectar.ui.contacts

import app.nectar.ui.components.readableWidth
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Link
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.contacts.ContactDirectory
import app.nectar.core.matrix.contacts.ContactNames
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.search.ContactSearch
import app.nectar.ui.components.BadgedAvatar
import app.nectar.ui.components.NetworkChip
import app.nectar.ui.components.rememberActionRunner
import app.nectar.ui.rooms.EmptyState

/**
 * Everyone you chat with, one entry per human across WhatsApp, Signal,
 * Telegram and the rest. Tap to see and unlink their accounts; "Link
 * contacts" (or a long-press) picks two or more and links them.
 * (Called "merging" in code; "link" in the UI, which is what people search for.)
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
    // Link mode can be on with nothing picked yet (from the Link button).
    var linkMode by rememberSaveable { mutableStateOf(false) }
    val selecting = linkMode || selected.isNotEmpty()
    fun endSelection() {
        selected = emptyList()
        linkMode = false
    }
    BackHandler(enabled = selecting) { endSelection() }

    val people = remember(state.people, query) {
        val q = query.trim()
        state.people
            .filter { p -> ContactSearch.matches(p, q) || p.networks.any { it.label.contains(q, ignoreCase = true) } }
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
                onRename = contacts::rename,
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
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("Link ${chosen.size} contacts?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "${chosen.joinToString(", ") { it.name }} will show as one person, with one row in your chat list. " +
                            "You can unlink any account later.",
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(ContactNames.MAX_NAME_LENGTH) },
                        label = { Text("Name (optional)") },
                        supportingText = { Text("Only you see it") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    val first = chosen.firstOrNull() ?: return@TextButton
                    runner.run("Couldn't link", onSuccess = {
                        endSelection()
                        runner.toast("Linked into ${ContactNames.clean(name) ?: first.name}")
                    }) {
                        chosen.drop(1).forEach { contacts.merge(first, it) }
                        if (name.isNotBlank()) contacts.rename(chosen.flatMapTo(HashSet()) { it.userIds }, name)
                    }
                }) { Text("Link") }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
        )
    }
    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("How linking contacts works") },
            text = {
                Text(
                    "Nectar groups the same person's accounts across bridges (WhatsApp, Signal, Telegram, Meta and more) " +
                        "into one contact. It links them automatically when bridges share a phone number or email, and " +
                        "suggests links when names match.\n\nTo link by hand: tap Link contacts (or long-press a contact), " +
                        "pick everyone who is the same person, then tap Link. You can also long-press a chat, or open a " +
                        "chat's info, and pick Link contact.\n\nTo change the name: tap the contact, then the pencil. Only you see the name you pick.\n\nTo split one off: tap the contact, then Unlink.\n\n" +
                        "Links and names are stored in your Matrix account, so they follow you to other devices.",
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
                        IconButton(onClick = { endSelection() }) { Icon(Icons.Filled.Close, "Cancel selection") }
                    },
                    title = { Text(if (selected.isEmpty()) "Link contacts" else "${selected.size} selected") },
                    actions = {
                        TextButton(onClick = { confirmMerge = true }, enabled = selected.size >= 2) { Text("Link") }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text("Contacts", fontWeight = FontWeight.SemiBold) },
                    actions = {
                        if (state.people.size >= 2) {
                            IconButton(onClick = { linkMode = true }) {
                                Icon(Icons.Outlined.Link, "Link contacts")
                            }
                        }
                        IconButton(onClick = { showHelp = true }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "How linking works") }
                    },
                )
            }
        },
        floatingActionButton = {
            if (!selecting && state.people.size >= 2) {
                ExtendedFloatingActionButton(
                    onClick = { linkMode = true },
                    icon = { Icon(Icons.Outlined.Link, null) },
                    text = { Text("Link contacts") },
                )
            }
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().readableWidth()) {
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
                    "Pick everyone who is the same person, then tap Link.",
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
                            "${state.suggestions.size} suggested ${if (state.suggestions.size == 1) "link" else "links"}",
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
                    if (query.isBlank()) "People you have one-to-one chats with show up here, grouped across networks. " +
                        "Once there are two or more, tap Link contacts to join the same person's accounts." else null,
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
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select to link")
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
