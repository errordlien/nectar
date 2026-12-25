package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ContactNames
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.scheduling.ScheduledMessage
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** For sign-ins from before Nectar encrypted its message store, which can't be done afterwards. */
@Composable
fun EncryptStorageDialog(onSignOut: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypt messages on this PC") },
        text = {
            Text(
                "Nectar now encrypts the messages it keeps on this PC with a key that only your Windows account can use. " +
                    "To switch it on, sign out and sign in again.\n\n" +
                    "Have your recovery key ready, or another verified device, so older encrypted messages can be read again.",
            )
        },
        confirmButton = { TextButton(onClick = onSignOut) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

/** Shown while this device can't read encrypted history yet. */
@Composable
fun SecurityBanner(session: MatrixSession, onVerify: () -> Unit) {
    val state by session.security.state.collectAsState()
    if (!state.needsVerification) return
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "This PC isn't verified yet, so older encrypted messages can't be read. " +
                    "Verify it with another device or your recovery key.",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = onVerify) { Text("Verify") }
            TextButton(onClick = session.security::skipPrompt) { Text("Later") }
        }
    }
}

@Composable
fun RecoveryKeyDialog(session: MatrixSession, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Enter recovery key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "The recovery key (or passphrase) you saved when you set up Nectar or Element. " +
                        "It verifies this PC and downloads your message keys.",
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it; error = null },
                    label = { Text("Recovery key") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = key.isNotBlank() && !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        runCatching { session.security.recover(key) }
                            .onSuccess { onDismiss() }
                            .onFailure { error = "That key didn't work: ${it.message ?: "unknown error"}" }
                        busy = false
                    }
                },
            ) { Text(if (busy) "Checking…" else "Unlock") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

private val pickerFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

/** Send-later presets plus a typed date and time. */
@Composable
fun ScheduleDialog(onDismiss: () -> Unit, onSchedule: (Long) -> Unit) {
    val zone = ZoneId.systemDefault()
    val now = LocalDateTime.now(zone)
    val presets = remember {
        val tomorrow9 = LocalDate.now(zone).plusDays(1).atTime(9, 0)
        val monday9 = LocalDate.now(zone).with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atTime(9, 0)
        listOf(
            "In 1 hour" to now.plusHours(1),
            "This evening (6 pm)" to LocalDate.now(zone).atTime(18, 0),
            "Tomorrow morning (9 am)" to tomorrow9,
            "Monday morning (9 am)" to monday9,
        ).filter { it.second.isAfter(now) }
    }
    var date by remember { mutableStateOf(LocalDate.now(zone).plusDays(1).toString()) }
    var time by remember { mutableStateOf("09:00") }
    val custom = runCatching { LocalDate.parse(date.trim()).atTime(LocalTime.parse(time.trim())) }.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send later") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { (label, at) ->
                    OutlinedButton(onClick = { onSchedule(at.atZone(zone).toInstant().toEpochMilli()) }, modifier = Modifier.fillMaxWidth()) {
                        Text("$label · ${at.format(pickerFormat)}")
                    }
                }
                HorizontalDivider()
                Text("Or pick a time", style = MaterialTheme.typography.labelLarge)
                Row {
                    OutlinedTextField(date, { date = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(time, { time = it }, label = { Text("Time (HH:MM)") }, singleLine = true, modifier = Modifier.width(130.dp))
                }
                when {
                    custom == null -> Text("Enter a date like 2026-12-24 and a 24-hour time like 17:30.", color = MaterialTheme.colorScheme.error)
                    !custom.isAfter(now) -> Text("That time has already passed.", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = custom != null && custom.isAfter(now),
                onClick = { custom?.let { onSchedule(it.atZone(zone).toInstant().toEpochMilli()) } },
            ) { Text("Schedule") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ScheduledDialog(session: MatrixSession, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val messages by session.scheduled.collectAsState(emptyList())
    val contacts by session.contacts.state.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scheduled messages") },
        text = {
            Column {
                if (messages.isEmpty()) Text("Nothing scheduled. Use the clock button next to Send to send a message later.")
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(messages.sortedBy { it.sendAtMillis }, key = { it.id }) { m -> ScheduledRow(m, chatName = contacts.personForRoom(m.roomId)?.customName ?: m.roomName,
                        onSendNow = { scope.launch { runCatching { session.scheduler.sendNow(m.id) }.onFailure { error = it.message } } },
                        onCancel = { scope.launch { runCatching { session.scheduler.cancel(m.id) }.onFailure { error = it.message } } },
                    ) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Your own name for [person], shown everywhere in Nectar, on your phone too. Same as Android's. */
@Composable
fun RenamePersonDialog(session: MatrixSession, person: Person, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(TextFieldValue(person.name, TextRange(0, person.name.length))) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun save(value: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                session.contacts.rename(person, value)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't rename: ${e.message ?: e}"
            } finally {
                busy = false
            }
        }
    }
    // Saving the name as it was isn't a choice of name.
    fun submit() = if (name.text.trim() == person.name) onDismiss() else save(name.text)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Rename") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.text.length <= ContactNames.MAX_NAME_LENGTH) name = it },
                    label = { Text("Name") },
                    placeholder = { Text(person.networkName) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                Text(
                    "Only you see this name. It syncs to your other devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (person.customName != null) {
                    TextButton(onClick = { save(null) }, enabled = !busy) { Text("Use “${person.networkName}” again") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { submit() }, enabled = !busy) { Text(if (busy) "Saving…" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
private fun ScheduledRow(message: ScheduledMessage, chatName: String, onSendNow: () -> Unit, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(chatName, style = MaterialTheme.typography.titleSmall)
        val at = java.time.Instant.ofEpochMilli(message.sendAtMillis).atZone(ZoneId.systemDefault()).format(pickerFormat)
        val where = when (message.delivery) {
            is ScheduledMessage.Delivery.Server -> "held by your server"
            is ScheduledMessage.Delivery.Device -> "sent by this PC, so Nectar must be running"
        }
        Text("$at · $where", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(message.body, maxLines = 3)
        message.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row {
            TextButton(onClick = onSendNow) { Text("Send now") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        HorizontalDivider()
    }
}
