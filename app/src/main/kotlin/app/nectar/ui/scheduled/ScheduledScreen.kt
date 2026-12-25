package app.nectar.ui.scheduled

import app.nectar.ui.components.readableWidth
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.scheduling.ScheduledMessage
import app.nectar.scheduling.WorkDeviceScheduler
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * Everything waiting to be sent, soonest first, with edit / send now /
 * cancel. [roomId] narrows it to one chat (opened from a conversation).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledScreen(session: MatrixSession, roomId: String?, onBack: (() -> Unit)?) {
    val scheduler = session.scheduler
    // One chat's, or those of the profile on screen.
    val all by (if (roomId == null) session.scheduled else scheduler.messages).collectAsStateWithLifecycle(emptyList())
    val messages = if (roomId == null) all else all.filter { it.roomId == roomId }
    val contacts by session.contacts.state.collectAsStateWithLifecycle()
    fun nameOf(message: ScheduledMessage) = contacts.personForRoom(message.roomId)?.customName ?: message.roomName
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ScheduledMessage?>(null) }
    var confirmCancel by remember { mutableStateOf<ScheduledMessage?>(null) }

    var busy by remember { mutableStateOf(false) }

    fun run(what: String, onSuccess: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "$what: ${e.message ?: e}"
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    }
                },
                title = { Text(if (roomId == null) "Scheduled" else "Scheduled in ${messages.firstOrNull()?.let(::nameOf) ?: "this chat"}", maxLines = 1) },
            )
        },
    ) { padding ->
        if (messages.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), Alignment.Center) {
                Text(
                    "Nothing scheduled.\nIn any chat, tap the clock next to Send to schedule a message.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp),
                )
            }
            return@Scaffold
        }
        LazyColumn(
            Modifier.padding(padding).fillMaxSize().readableWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (messages.any { it.delivery is ScheduledMessage.Delivery.Device }) {
                item(key = "exact-alarms") { ExactAlarmBanner(onGranted = scheduler::rearm) }
            }
            items(messages, key = { it.id }) { message ->
                ScheduledCard(
                    message = message,
                    chatName = if (roomId == null) nameOf(message) else null,
                    onEdit = { editing = message },
                    onSendNow = { run("Couldn't send") { scheduler.sendNow(message.id) } },
                    onCancel = { confirmCancel = message },
                )
            }
        }
    }

    editing?.let { message ->
        ScheduleDialog(
            title = "Edit scheduled message",
            initialAtMillis = message.sendAtMillis,
            initialText = message.body,
            busy = busy,
            onDismiss = { editing = null },
            onConfirm = { text, at ->
                // The dialog stays open (with the edits) until the update lands.
                run("Couldn't update", onSuccess = { editing = null }) {
                    scheduler.update(message.id, text ?: message.body, at)
                }
            },
        )
    }
    confirmCancel?.let { message ->
        AlertDialog(
            onDismissRequest = { confirmCancel = null },
            text = { Text("Cancel this message? It won't be sent.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = null
                    run("Couldn't cancel") { scheduler.cancel(message.id) }
                }) { Text("Cancel message") }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = null }) { Text("Keep") } },
        )
    }
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun ScheduledCard(
    message: ScheduledMessage,
    /** The chat it's for; null when the screen is about one chat. */
    chatName: String?,
    onEdit: () -> Unit,
    onSendNow: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (chatName != null) Text(chatName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(formatScheduleTime(message.sendAtMillis), style = MaterialTheme.typography.titleSmall)
            Text(message.body, style = MaterialTheme.typography.bodyLarge)
            Text(
                when (val d = message.delivery) {
                    is ScheduledMessage.Delivery.Server -> "Held by your server, sends even if this phone is off"
                    is ScheduledMessage.Delivery.Device -> "Sends from this phone" + (d.reason?.let { " ($it)" } ?: "")
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            message.lastError?.let {
                Text("Last try failed: $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onSendNow) { Text("Send now") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

/**
 * On-device sends run late in Doze unless exact alarms are allowed (off by
 * default from Android 14). Offers the settings page and re-arms once granted.
 */
@Composable
private fun ExactAlarmBanner(onGranted: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(WorkDeviceScheduler.canUseExactAlarms(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val now = WorkDeviceScheduler.canUseExactAlarms(context)
            if (now && !allowed) onGranted()
            allowed = now
        }
    }
    if (allowed || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Your server can't hold some of these, so this phone sends them. " +
                    "Allow alarms so they go out on time instead of when Android next wakes the app.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
                )
            }) { Text("Allow alarms") }
        }
    }
}
