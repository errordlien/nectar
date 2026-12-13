package app.nectar.ui.push

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.push.PushManager
import app.nectar.push.PushStatus

/** Push status, and choosing or switching off the push service. */
@Composable
fun NotificationsDialog(push: PushManager, onDismiss: () -> Unit) {
    val status by push.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context.findActivity()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Notifications") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(describe(status), style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Nectar uses UnifiedPush, so no Google services are involved. Your homeserver only " +
                        "sends which message is new; Nectar fetches and decrypts it on this phone.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            when (status) {
                PushStatus.NoDistributor -> TextButton(onClick = { context.openUrl(GET_DISTRIBUTOR_URL) }) {
                    Text("Get a push app")
                }
                PushStatus.Off, PushStatus.NotChosen, PushStatus.Idle -> TextButton(
                    onClick = { activity?.let(push::choose) },
                    enabled = activity != null,
                ) { Text("Turn on") }
                is PushStatus.Failed -> TextButton(
                    onClick = { activity?.let(push::change) },
                    enabled = activity != null,
                ) { Text("Try again") }
                is PushStatus.Active, is PushStatus.Registering -> TextButton(onClick = onDismiss) { Text("Done") }
            }
        },
        dismissButton = {
            when (status) {
                is PushStatus.Active, is PushStatus.Registering, is PushStatus.Failed -> Column {
                    TextButton(onClick = { activity?.let(push::change) }, enabled = activity != null) {
                        Text("Change push app")
                    }
                    TextButton(onClick = push::turnOff) { Text("Turn off") }
                }
                else -> TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

private fun describe(status: PushStatus): String = when (status) {
    PushStatus.Idle -> "Push isn't set up yet."
    PushStatus.Off -> "Push is off. You'll only get messages and calls while Nectar is open."
    PushStatus.NoDistributor ->
        "To get messages and calls while Nectar is closed, install a UnifiedPush app such as ntfy " +
            "(it can use your own ntfy server), then come back here."
    PushStatus.NotChosen -> "Pick which push app Nectar should use."
    is PushStatus.Registering -> "Connecting to ${status.distributor}…"
    is PushStatus.Active -> "On, through ${status.distributor}.\nGateway: ${status.gateway}"
    is PushStatus.Failed -> status.message
}

private const val GET_DISTRIBUTOR_URL = "https://unifiedpush.org/users/distributors/"

private fun Context.openUrl(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
