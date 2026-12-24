package app.nectar.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.profiles.Profile
import app.nectar.core.matrix.profiles.ProfileEntry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

@Composable
private fun ProfileDot(title: String, color: Int, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(Profile.COLORS[color.mod(Profile.COLORS.size)].second)), Alignment.Center) {
        Text(title.trimStart('@').take(1).uppercase(), color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ColorPicker(selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Profile.COLORS.forEachIndexed { i, (name, argb) ->
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .then(if (i == selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .selectable(selected = i == selected, role = Role.RadioButton) { onPick(i) }
                    .semantics { contentDescription = name },
            )
        }
    }
}

/** Top of the rail: the profile on screen, and a menu to switch. */
@Composable
internal fun ProfileButton(
    profiles: List<ProfileEntry>,
    onSelect: (ProfileEntry) -> Unit,
    onManage: () -> Unit,
    onAdd: () -> Unit,
) {
    val current = profiles.firstOrNull { it.isCurrent } ?: return
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
        RailTooltip("${current.title}: switch profile") {
            Box(Modifier.clip(CircleShape).clickable { menu = true }.semantics { contentDescription = "Switch profile" }) {
                ProfileDot(current.title, current.profile.color, 40.dp)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            profiles.forEach { entry ->
                DropdownMenuItem(
                    leadingIcon = { ProfileDot(entry.title, entry.profile.color, 32.dp) },
                    text = { ProfileText(entry) },
                    trailingIcon = if (entry.isCurrent) ({ Icon(Icons.Default.Check, "On screen") }) else null,
                    onClick = {
                        menu = false
                        if (!entry.isCurrent) onSelect(entry)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Add a profile") }, onClick = { menu = false; onAdd() })
            DropdownMenuItem(text = { Text("Change profiles") }, onClick = { menu = false; onManage() })
        }
    }
}

@Composable
private fun ProfileText(entry: ProfileEntry) {
    Column {
        Text(entry.title, style = MaterialTheme.typography.bodyLarge)
        Text(entry.userId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The profiles of the Matrix account on screen, to pick one to change. */
@Composable
fun ProfilesDialog(entries: List<ProfileEntry>, onEdit: (ProfileEntry) -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Profiles") },
        text = {
            Column(Modifier.widthIn(min = 380.dp, max = 460.dp).heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Keep work and home apart: each profile shows the bridges you pick, or has a Matrix login of its own.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                entries.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onEdit(entry) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProfileDot(entry.title, entry.profile.color, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Box(Modifier.weight(1f)) { ProfileText(entry) }
                        TextButton(onClick = { onEdit(entry) }) { Text("Change") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onAdd) { Text("Add a profile") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Name, colour, and whether it uses the Matrix login on screen or one of its own. */
@Composable
fun AddProfileDialog(
    session: MatrixSession,
    /** The one after the colours in use. */
    firstColor: Int,
    onNewLogin: (name: String, color: Int) -> Unit,
    onAdded: (profileId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(firstColor.mod(Profile.COLORS.size)) }
    var newLogin by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a profile") },
        text = {
            Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    label = { Text("Name") },
                    placeholder = { Text("Work") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ColorPicker(color) { color = it }
                LoginChoice("Same Matrix login", "Uses ${session.userId}. You pick which bridges it shows.", !newLogin) { newLogin = false }
                LoginChoice("Different Matrix login", "Another account, on this server or a different one, with its own bridges.", newLogin) { newLogin = true }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !busy,
                onClick = {
                    if (newLogin) return@TextButton onNewLogin(name, color)
                    busy = true
                    scope.launch {
                        try {
                            onAdded(session.profiles.add(name, color).id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = "Couldn't add the profile: ${e.message}"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (newLogin) "Sign in" else "Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LoginChoice(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One profile: its name and colour, and which bridges it shows. */
@Composable
fun ProfileDialog(session: MatrixSession, profileId: String, onDismiss: () -> Unit) {
    val profiles = session.profiles
    val view by profiles.view.collectAsState()
    val sources by profiles.available.collectAsState()
    val account by session.account.profile.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val set = view.set
    val profile = set.find(profileId)
    if (profile == null) {
        // Deleted, here or on another device.
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    LaunchedEffect(session) { profiles.refreshSources() }
    fun titleOf(p: Profile) = p.name.ifBlank { account.name }
    fun save(change: suspend () -> Unit) {
        error = null
        scope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't save that: ${e.message}"
            }
        }
    }
    var name by remember(profile.name) { mutableStateOf(profile.name) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        val onlyHere = sources.any { source -> set.profilesFor(source.key).singleOrNull()?.id == profileId }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${titleOf(profile)}?") },
            text = {
                Text(
                    "No chats are deleted, and your bridges stay connected." +
                        if (onlyHere) " What only this profile shows will show in all your other profiles." else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    save { profiles.remove(profileId) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleOf(profile)) },
        text = {
            Column(
                Modifier.widthIn(min = 420.dp, max = 520.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        name,
                        { name = it },
                        label = { Text("Name") },
                        placeholder = { Text(account.name) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(enabled = name.trim() != profile.name, onClick = { save { profiles.edit(profileId, name, profile.color) } }) { Text("Save") }
                }
                ColorPicker(profile.color) { save { profiles.edit(profileId, profile.name, it) } }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                HorizontalDivider()
                Text("Show in this profile", style = MaterialTheme.typography.titleSmall)
                if (set.profiles.size == 1) {
                    Text("This is your only profile on ${session.userId}, so it shows everything. Add another one with the same Matrix login to split your bridges between them.")
                } else {
                    sources.forEach { source ->
                        val shownIn = set.profilesFor(source.key)
                        val here = shownIn.any { it.id == profileId }
                        val others = shownIn.filter { it.id != profileId }.joinToString { titleOf(it) }
                        // Every chat has to show somewhere, so the last profile that has it keeps it.
                        val locked = here && others.isEmpty()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source.title, style = MaterialTheme.typography.bodyLarge)
                                val where = if (locked) "Only in this profile" else if (here) "Also in $others" else "In $others"
                                Text(
                                    listOfNotNull(source.detail, where).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = here, enabled = !locked, onCheckedChange = { save { profiles.setShown(source.key, profileId, it) } })
                        }
                    }
                    Text(
                        "Turn a bridge off in a profile to hide its chats there. Messages and calls still notify you, whichever profile is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (view.profile.id != profileId) TextButton(onClick = { session.selectProfile(profileId) }) { Text("Switch to it") }
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            if (set.profiles.size > 1) TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
    )
}
