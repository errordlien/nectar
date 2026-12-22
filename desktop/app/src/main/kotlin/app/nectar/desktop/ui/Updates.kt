package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.DesktopUpdates
import app.nectar.desktop.update.UpdateState
import java.awt.Desktop
import java.net.URI

/** Null when this build doesn't update itself (run from source, or a PR build). */
val LocalUpdates = staticCompositionLocalOf<DesktopUpdates?> { null }

private const val NEW_KEY_URL = "https://github.com/settings/personal-access-tokens/new"

/** Across the top of the window when there's an update to install, or updates need setting up. */
@Composable
fun UpdateBanner() {
    val updates = LocalUpdates.current ?: return
    val state by updates.state.collectAsState()
    val inCall = LocalDesktopCalls.current?.current?.collectAsState()?.value != null
    /** The version "Later" was chosen for; the button in the left rail stays. */
    var postponed by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf(updates.lastFailure) }
    var setupDismissed by remember { mutableStateOf(DesktopPrefs.updateSetupDismissed) }
    var showDialog by remember { mutableStateOf(false) }

    val s = state
    when {
        s is UpdateState.Installing -> Banner("Closing to install Nectar ${s.version}. It will reopen by itself.") {}
        failure != null -> Banner(failure.orEmpty()) {
            TextButton(onClick = { showDialog = true }) { Text("Details") }
            TextButton(onClick = { failure = null }) { Text("Dismiss") }
        }
        s is UpdateState.Ready && postponed != s.update.version -> Banner(
            if (inCall) "Nectar ${s.update.version} is ready. You can update when your call ends." else "Nectar ${s.update.version} is ready.",
        ) {
            TextButton(onClick = { browse(s.update.pageUrl) }) { Text("What's new") }
            TextButton(onClick = { postponed = s.update.version }) { Text("Later") }
            Button(onClick = updates::install, enabled = !inCall) { Text("Restart to update") }
        }
        s is UpdateState.NeedsKey && (s.rejected || !setupDismissed) -> Banner(
            if (s.rejected) "GitHub no longer accepts your update key, so Nectar can't update." else "Nectar can update itself once you add a GitHub key.",
        ) {
            if (!s.rejected) {
                TextButton(onClick = { DesktopPrefs.updateSetupDismissed = true; setupDismissed = true }) { Text("Not now") }
            }
            TextButton(onClick = { showDialog = true }) { Text(if (s.rejected) "Replace key" else "Set up") }
        }
    }
    if (showDialog) UpdatesDialog(onDismiss = { showDialog = false })
}

@Composable
private fun Banner(text: String, actions: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            actions()
        }
    }
}

/** In the left rail only while an update is waiting, like Chrome's update button. */
@Composable
fun UpdateRailButton(onClick: () -> Unit) {
    val updates = LocalUpdates.current ?: return
    val state by updates.state.collectAsState()
    val ready = state as? UpdateState.Ready ?: return
    ToolButton(Icons.Default.SystemUpdateAlt, "Update to ${ready.update.version}", tint = MaterialTheme.colorScheme.primary, onClick = onClick)
}

/** Settings → Updates: version, status, check now, and the GitHub key. */
@Composable
fun UpdatesDialog(onDismiss: () -> Unit) {
    val updates = LocalUpdates.current
    if (updates == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Updates") },
            text = { Text("This build doesn't update itself. Install Nectar from the GitHub release to get automatic updates.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        )
        return
    }
    val state by updates.state.collectAsState()
    val inCall = LocalDesktopCalls.current?.current?.collectAsState()?.value != null
    var key by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(updates.hasKey) }
    val s = state
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Updates") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("You have Nectar ${updates.currentVersion}.", style = MaterialTheme.typography.bodyLarge)
                Text(
                    when (s) {
                        UpdateState.Idle -> "Nectar checks for updates every few hours while it's running."
                        UpdateState.Checking -> "Checking for updates…"
                        UpdateState.UpToDate -> "You're up to date."
                        is UpdateState.Downloading -> "Downloading ${s.version}… ${s.percent}%"
                        is UpdateState.Ready -> "Nectar ${s.update.version} is ready to install." + if (inCall) " You can update when your call ends." else ""
                        is UpdateState.Installing -> "Installing ${s.version}…"
                        is UpdateState.NeedsKey ->
                            if (s.rejected) "GitHub didn't accept the key. It may have expired, or it can't read the Nectar repo." else "Add a GitHub key below to get updates."
                        is UpdateState.Failed -> s.message
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (s is UpdateState.Downloading) LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth())
                updates.lastFailure?.let {
                    Text(
                        "$it The installer's log is install.log in %LOCALAPPDATA%\\NectarUpdates.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                HorizontalDivider()
                Text("GitHub key", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Nectar's repo is private, so downloads need a key. Create a fine-grained token with access to only " +
                        "the nectar repository and the Contents permission set to Read-only, then paste it here. " +
                        "Windows encrypts it for your user account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.trim() },
                    singleLine = true,
                    label = { Text(if (hasKey) "Replace the saved key" else "Paste the key") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    TextButton(onClick = { browse(NEW_KEY_URL) }) { Text("Create a key") }
                    if (hasKey) TextButton(onClick = { updates.setKey(null); hasKey = false }) { Text("Remove key") }
                    TextButton(onClick = { updates.setKey(key); key = ""; hasKey = true }, enabled = key.isNotEmpty()) { Text("Save key") }
                }
            }
        },
        confirmButton = {
            if (s is UpdateState.Ready) {
                Button(onClick = updates::install, enabled = !inCall) { Text("Restart to update") }
            } else {
                TextButton(
                    onClick = updates::check,
                    enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading && s !is UpdateState.Installing,
                ) { Text("Check now") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private fun browse(url: String) {
    runCatching { Desktop.getDesktop().browse(URI(url)) }
}
