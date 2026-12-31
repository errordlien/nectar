package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.security.SasEmoji
import app.nectar.core.matrix.security.VerificationFlow
import app.nectar.core.matrix.security.VerificationStep
import app.nectar.core.matrix.security.VerificationTarget
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** Which way the user wants to unlock this PC's encrypted history. */
@Composable
fun ConfirmIdentityDialog(
    hasOtherDevices: Boolean?,
    onVerifyWithDevice: () -> Unit,
    onEnterRecoveryKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm it's you") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Verify this PC so it can read your encrypted messages. Use another device where you're " +
                        "already signed in (your phone with Nectar or Element), or your recovery key.",
                )
                if (hasOtherDevices == false) {
                    Text(
                        "No other signed-in device was found, so use your recovery key.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                    if (hasOtherDevices != false) {
                        TextButton(onClick = onVerifyWithDevice) { Text("Use another device") }
                    }
                    TextButton(onClick = onEnterRecoveryKey) { Text("Enter recovery key") }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } },
    )
}

/**
 * Emoji (SAS) verification in either direction: this PC asking another
 * device, or another device asking this PC. Shown whenever a flow is active.
 */
@Composable
fun VerificationDialog(flow: VerificationFlow) {
    val step by flow.step.collectAsState()
    val phoneNotified by flow.phoneNotified.collectAsState()
    if (step is VerificationStep.Idle) return
    val close = {
        when (step) {
            VerificationStep.Done, VerificationStep.Failed, is VerificationStep.Cancelled -> flow.dismiss()
            else -> flow.cancel()
        }
    }
    val s = step
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                when (s) {
                    is VerificationStep.Incoming -> "Verification requested"
                    is VerificationStep.Compare -> "Compare emojis"
                    VerificationStep.Done -> "Verified"
                    is VerificationStep.Cancelled -> "Verification cancelled"
                    VerificationStep.Failed -> "Verification failed"
                    else -> "Verify this PC"
                },
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (s) {
                    VerificationStep.Idle -> Unit
                    is VerificationStep.Requesting -> {
                        Waiting(
                            when (val t = s.target) {
                                VerificationTarget.ThisDevice -> if (phoneNotified) {
                                    "Nectar on your phone should show a notification shortly. Tap it to accept. " +
                                        "Or accept in Nectar or Element on any device where you're signed in."
                                } else {
                                    "Open Nectar or Element on your phone (or another device where you're signed in) " +
                                        "and accept the verification request there."
                                }
                                is VerificationTarget.User -> "Waiting for ${t.userId} to accept on their device."
                            },
                        )
                        AskAgain(flow)
                    }
                    is VerificationStep.Incoming -> {
                        val own = s.deviceName ?: s.deviceId
                        Text(
                            "${s.fromName ?: s.fromUserId} wants to verify from \"$own\" (${s.deviceId}), first seen " +
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                    .format(Date(s.firstSeenMillis)) + ".",
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            "Only accept if you just started this on your other device.",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                    VerificationStep.Starting -> Waiting("Exchanging keys…")
                    is VerificationStep.Compare -> {
                        Text("Check these appear in the same order on the other screen.", textAlign = TextAlign.Center)
                        if (s.emojis.isNotEmpty()) {
                            EmojiGrid(s.emojis)
                        } else {
                            Text(s.decimals.joinToString("   "), style = MaterialTheme.typography.headlineMedium)
                        }
                    }
                    VerificationStep.Confirming -> Waiting("Waiting for the other device to confirm…")
                    VerificationStep.Done -> {
                        Text("✅", style = MaterialTheme.typography.displayMedium)
                        Text(
                            "Keys will now be shared with this PC. Messages may take a moment to decrypt.",
                            textAlign = TextAlign.Center,
                        )
                    }
                    is VerificationStep.Cancelled -> s.reason?.let { Text(it, textAlign = TextAlign.Center) }
                    VerificationStep.Failed -> Text(
                        "Try again, or use your recovery key instead.",
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmButton = {
            when (s) {
                is VerificationStep.Incoming -> TextButton(onClick = flow::accept) { Text("Start") }
                is VerificationStep.Compare -> TextButton(onClick = flow::confirm) { Text("They match") }
                VerificationStep.Done -> TextButton(onClick = close) { Text("Continue") }
                is VerificationStep.Cancelled, VerificationStep.Failed -> TextButton(onClick = close) { Text("Close") }
                else -> Unit
            }
        },
        dismissButton = {
            when (s) {
                is VerificationStep.Incoming -> TextButton(onClick = close) { Text("Ignore") }
                is VerificationStep.Compare -> TextButton(onClick = flow::mismatch) { Text("They don't match") }
                is VerificationStep.Requesting, VerificationStep.Starting, VerificationStep.Confirming ->
                    TextButton(onClick = close) { Text("Cancel") }
                else -> Unit
            }
        },
    )
}

@Composable
private fun Waiting(text: String) {
    CircularProgressIndicator()
    Text(text, textAlign = TextAlign.Center)
}

/** Shown when a request goes unanswered: a phone where Nectar was closed can miss the first one. */
@Composable
private fun AskAgain(flow: VerificationFlow) {
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(10_000)
        waited = true
    }
    if (!waited) return
    Text(
        "Nothing there? Keep the app open on the other device and ask again.",
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
    )
    TextButton(onClick = flow::askAgain) { Text("Ask again") }
}

@Composable
private fun EmojiGrid(emojis: List<SasEmoji>) {
    // 7 emojis: rows of 4 and 3, like Element.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        emojis.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { e ->
                    Column(Modifier.width(80.dp).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(e.symbol, style = MaterialTheme.typography.displaySmall)
                        Text(e.description, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
