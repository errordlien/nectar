package app.nectar.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.swarm.SwarmAccess
import app.nectar.core.matrix.swarm.SwarmLibrary
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.ThemeMode
import app.nectar.desktop.isWindows
import app.nectar.ui.shared.marked
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.launch

/** Settings → Notifications: what works on this PC and a test pop-up. */
@Composable
fun NotificationsDialog(supported: Boolean, onTest: () -> Boolean, onDismiss: () -> Unit) {
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Notifications") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (supported) {
                        "New messages pop up while Nectar is open or minimised to the tray. " +
                            "Closing the window keeps Nectar running in the tray; Quit from the tray stops notifications."
                    } else {
                        "Windows didn't give Nectar a notification area, so pop-ups can't show on this PC."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Click a pop-up to open its chat. Chats you marked low priority don't pop up here, " +
                        "because Windows can't show a pop-up without its sound.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Nothing showing? Check Windows Settings → System → Notifications: notifications on, " +
                        "Do not disturb off, and Nectar (or Java) allowed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = {
                result = if (onTest()) "Sent. If nothing popped up, check the Windows settings above." else "Couldn't show a notification on this PC."
            }, enabled = supported) { Text("Send a test") }
        },
        dismissButton = {
            if (isWindows) TextButton(onClick = { openWindowsNotificationSettings() }) { Text("Windows settings") }
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

private fun openWindowsNotificationSettings() {
    runCatching { ProcessBuilder("cmd", "/c", "start", "", "ms-settings:notifications").start() }
        .recoverCatching { Desktop.getDesktop().browse(URI("ms-settings:notifications")) }
}

/** Settings → General: theme, read receipts and syncing. Changes count at once. */
@Composable
fun GeneralSettingsDialog(
    /** Whose Matrix account the settings sync with, when there are several. */
    account: String?,
    swarm: SwarmLibrary,
    onDismiss: () -> Unit,
) {
    val settings by DesktopPrefs.general.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("General") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Theme", style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(settings.theme == mode, onClick = { DesktopPrefs.update { it.copy(theme = mode) } }, label = { Text(mode.label) })
                    }
                }
                HorizontalDivider()
                SwitchRow(
                    "Read receipts",
                    "Let people see when you've read their messages. Off sends private receipts, which still sync your devices.",
                    settings.sendReadReceipts,
                ) { on -> DesktopPrefs.update { it.copy(sendReadReceipts = on) } }
                HorizontalDivider()
                SwitchRow(
                    "Sync settings",
                    "Keep the theme, read receipts and emoticons the same in your other Hive apps, through " +
                        "${account?.let { "$it's" } ?: "your"} Matrix account.",
                    settings.syncSettings,
                ) { on -> DesktopPrefs.update { it.copy(syncSettings = on) } }
                SwarmSearchSetting(swarm)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SwitchRow(title: String, explanation: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Only there for someone whose server has something from Swarm on it. */
@Composable
private fun SwarmSearchSetting(library: SwarmLibrary) {
    val swarm by library.state.collectAsState()
    LaunchedEffect(library) { library.refresh() }
    var unlocking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (swarm.access == SwarmAccess.Open || swarm.access == SwarmAccess.Locked) {
        HorizontalDivider()
        SwitchRow(
            "Search Swarm",
            "Find your Swarm projects, docs and chats from Nectar's search. They're opened on this PC only, with your recovery key. " +
                "Off removes the copies here; Swarm keeps its own.",
            swarm.access == SwarmAccess.Open,
        ) { on -> if (on) unlocking = true else scope.launch { library.lock() } }
    }
    if (unlocking) SwarmUnlockDialog(library) { unlocking = false }
}

/** Settings → Sending: emoticon conversion and the GIF search key. */
@Composable
fun SendingSettingsDialog(onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(DesktopPrefs.klipyKeyOverride.orEmpty()) }
    var autoEmoji by remember { mutableStateOf(DesktopPrefs.general.value.autoEmoji) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sending") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow(
                    "Emoticons to emoji",
                    "Turn :) :P :D ;) and friends into emoji as you type. Code and links are left alone.",
                    autoEmoji,
                ) { autoEmoji = it }
                HorizontalDivider()
                Text("GIFs", style = MaterialTheme.typography.titleSmall)
                Text(
                    "GIF search uses KLIPY (Google shut down Tenor's API in 2026). " +
                        if (DesktopPrefs.bundledKlipyKey != null) {
                            "This build has a key built in; enter your own only to replace it."
                        } else {
                            "Get a free API key at partner.klipy.com and paste it here."
                        },
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.trim() },
                    singleLine = true,
                    label = { Text("KLIPY API key") },
                )
                Text(
                    "You can always send a GIF file from your PC with the paperclip or by dropping it on the chat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                DesktopPrefs.klipyKeyOverride = key.ifBlank { null }
                DesktopPrefs.update { it.copy(autoEmoji = autoEmoji) }
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://partner.klipy.com")) } }) { Text("Get a key") }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
