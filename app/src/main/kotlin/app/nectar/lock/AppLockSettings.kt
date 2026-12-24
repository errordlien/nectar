package app.nectar.lock

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.prefs.AppPrefs
import app.nectar.prefs.NotificationText
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.SwitchRow

/** The rows for the app lock, and for hiding messages in notifications, in Settings > Privacy. */
@Composable
fun AppLockSettings(store: AppPrefs) {
    val context = LocalContext.current
    val prefs by store.state.collectAsStateWithLifecycle()
    var pickingDelay by remember { mutableStateOf(false) }
    var pickingText by remember { mutableStateOf(false) }
    var needsScreenLock by remember { mutableStateOf(false) }
    // Asked both ways: on proves the prompt works on this phone, off stops a borrower removing the lock.
    val authenticator = rememberAuthenticator { store.update { it.copy(appLock = !it.appLock) } }

    SwitchRow(
        Icons.Outlined.Fingerprint,
        "App lock",
        "Open Nectar with your fingerprint, face or your phone's PIN. Calls can still be answered.",
        prefs.appLock,
    ) { on ->
        if (!authenticator.ask(if (on) "Turn on app lock" else "Turn off app lock")) {
            if (on) needsScreenLock = true else store.update { it.copy(appLock = false) }
        }
    }
    if (prefs.appLock) {
        SettingsRow(Icons.Outlined.Timer, "Lock Nectar", prefs.lockAfter.label, onClick = { pickingDelay = true })
    }
    SettingsRow(
        Icons.Outlined.NotificationsOff,
        "Message text in notifications",
        when {
            prefs.notificationText != NotificationText.HideWhileLocked -> prefs.notificationText.label
            prefs.appLock -> "Hidden while Nectar is locked"
            else -> "Shown. Hidden while Nectar is locked, if you turn on app lock."
        },
        onClick = { pickingText = true },
    )

    if (pickingDelay) {
        ChoiceDialog("Lock Nectar", LockAfter.entries, prefs.lockAfter, { it.label }, onDismiss = { pickingDelay = false }) { choice ->
            store.update { it.copy(lockAfter = choice) }
        }
    }
    if (pickingText) {
        ChoiceDialog(
            "Message text in notifications",
            NotificationText.entries,
            prefs.notificationText,
            { it.label },
            note = "Hidden notifications show only who it's from. You can't reply from them, and Android Auto can't read them out.",
            onDismiss = { pickingText = false },
        ) { choice -> store.update { it.copy(notificationText = choice) } }
    }
    if (needsScreenLock) {
        AlertDialog(
            onDismissRequest = { needsScreenLock = false },
            title = { Text("Set a screen lock first") },
            text = { Text("App lock uses your phone's own PIN, pattern, password or fingerprint, and this phone doesn't have one yet.") },
            confirmButton = {
                TextButton(onClick = {
                    needsScreenLock = false
                    runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { needsScreenLock = false }) { Text("Not now") } },
        )
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    choices: List<T>,
    selected: T,
    label: (T) -> String,
    note: String? = null,
    onDismiss: () -> Unit,
    onPick: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { choice ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = choice == selected, onClick = {
                                onPick(choice)
                                onDismiss()
                            })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label(choice))
                    }
                }
                note?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
