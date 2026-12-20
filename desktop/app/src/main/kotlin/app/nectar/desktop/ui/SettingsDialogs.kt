package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.nectar.desktop.DesktopPrefs
import app.nectar.desktop.isWindows
import java.awt.Desktop
import java.net.URI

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

/** Settings → GIFs and sending: the GIF search key. */
@Composable
fun SendingSettingsDialog(onDismiss: () -> Unit) {
    var key by remember { mutableStateOf(DesktopPrefs.klipyKeyOverride.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("GIFs") },
        text = {
            Column(Modifier.widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://partner.klipy.com")) } }) { Text("Get a key") }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
