package app.nectar.lock

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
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
import app.nectar.ui.components.SettingsRow
import app.nectar.ui.components.SwitchRow

/** The app lock's rows in Settings > Privacy. */
@Composable
fun AppLockSettings(store: AppPrefs) {
    val context = LocalContext.current
    val prefs by store.state.collectAsStateWithLifecycle()
    var pickingDelay by remember { mutableStateOf(false) }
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
        SwitchRow(
            Icons.Outlined.NotificationsOff,
            "Hide messages in notifications",
            "Notifications say there's a new message, but not who from or what it says. " +
                "You can't reply from them, and Android Auto can't read them out. Calls still show who's calling.",
            prefs.hideNotificationContent,
        ) { v -> store.update { it.copy(hideNotificationContent = v) } }
    }

    if (pickingDelay) {
        AlertDialog(
            onDismissRequest = { pickingDelay = false },
            title = { Text("Lock Nectar") },
            text = {
                Column {
                    LockAfter.entries.forEach { choice ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = prefs.lockAfter == choice, onClick = {
                                    store.update { it.copy(lockAfter = choice) }
                                    pickingDelay = false
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = prefs.lockAfter == choice, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(choice.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingDelay = false }) { Text("Close") } },
        )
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
