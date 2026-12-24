package app.nectar.ui.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.profiles.ChatSource
import app.nectar.core.matrix.profiles.Profile
import app.nectar.core.matrix.profiles.ProfileSet
import app.nectar.ui.components.SectionHeader
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.readableWidth
import app.nectar.ui.components.rememberActionRunner

/** One profile: its name and colour, and which bridges it shows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(session: MatrixSession, profileId: String, onBack: () -> Unit) {
    val profiles = session.profiles
    val view by profiles.view.collectAsStateWithLifecycle()
    val sources by profiles.available.collectAsStateWithLifecycle()
    val account by session.account.profile.collectAsStateWithLifecycle()
    val runner = rememberActionRunner()
    val set = view.set
    val profile = set.find(profileId)
    if (profile == null) {
        // Deleted, here or on another device.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    LaunchedEffect(session) { profiles.refreshSources() }
    fun titleOf(p: Profile) = p.name.ifBlank { account.name }

    var name by rememberSaveable(profile.name) { mutableStateOf(profile.name) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    if (confirmDelete) {
        val onlyHere = sources.filter { source -> set.profilesFor(source.key).singleOrNull()?.id == profileId }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${titleOf(profile)}?") },
            text = {
                Text(
                    "No chats are deleted, and your bridges stay connected." +
                        if (onlyHere.isEmpty()) "" else " What only this profile shows (${onlyHere.joinToString { it.label }}) will show in all your other profiles.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    runner.run("Couldn't delete the profile") { profiles.remove(profileId) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(titleOf(profile), maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(runner.snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().readableWidth().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    label = { Text("Name") },
                    placeholder = { Text(account.name) },
                    singleLine = true,
                    trailingIcon = if (name.trim() != profile.name) {
                        { TextButton(onClick = { runner.run("Couldn't rename it") { profiles.edit(profileId, name, profile.color) } }) { Text("Save") } }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                ProfileColorPicker(profile.color) { runner.run("Couldn't change the colour") { profiles.edit(profileId, profile.name, it) } }
                if (view.profile.id != profileId) {
                    Button(onClick = { session.selectProfile(profileId) }, modifier = Modifier.fillMaxWidth()) { Text("Switch to this profile") }
                }
            }

            SectionHeader("Show in this profile")
            if (set.profiles.size == 1) {
                Text(
                    "This is your only profile on ${session.userId}, so it shows everything. Add another one with the same Matrix login to split your bridges between them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            } else {
                sources.forEach { source ->
                    SourceRow(source, set, profileId, ::titleOf) { shown ->
                        runner.run("Couldn't save that") { profiles.setShown(source.key, profileId, shown) }
                    }
                }
                Text(
                    "Turn a bridge off in a profile to hide its chats there. Messages and calls still notify you, whichever profile is open.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                SettingsRow(
                    Icons.Outlined.Delete,
                    "Delete this profile",
                    tint = MaterialTheme.colorScheme.error,
                    titleColor = MaterialTheme.colorScheme.error,
                    onClick = { confirmDelete = true },
                )
            }
            Spacer(Modifier.size(32.dp))
        }
    }
}

internal val ChatSource.label: String get() = if (detail == null || key.startsWith("network:") || key == "matrix") title else "$title $detail"

@Composable
private fun SourceRow(source: ChatSource, set: ProfileSet, profileId: String, titleOf: (Profile) -> String, onChange: (Boolean) -> Unit) {
    val shownIn = set.profilesFor(source.key)
    val here = shownIn.any { it.id == profileId }
    val others = shownIn.filter { it.id != profileId }.joinToString { titleOf(it) }
    // Every chat has to show somewhere, so the last profile that has it keeps it.
    val locked = here && others.isEmpty()
    val where = when {
        locked -> "Only in this profile"
        here -> "Also in $others"
        else -> "In $others"
    }
    SettingsRow(
        Icons.Outlined.Hub,
        source.title,
        listOfNotNull(source.detail, where).joinToString("\n"),
        onClick = if (locked) null else ({ onChange(!here) }),
    ) {
        Switch(checked = here, onCheckedChange = if (locked) null else onChange, enabled = !locked)
    }
}
