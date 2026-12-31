package app.nectar.ui.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.security.SasEmoji
import app.nectar.core.matrix.security.VerificationFlow
import app.nectar.core.matrix.security.VerificationStep
import app.nectar.core.matrix.security.VerificationTarget
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/** Emoji (SAS) verification, for this device or for a contact, in either direction. */
@Composable
internal fun VerificationScreen(flow: VerificationFlow, onClose: () -> Unit) {
    val step by flow.step.collectAsStateWithLifecycle()
    val phoneNotified by flow.phoneNotified.collectAsStateWithLifecycle()
    val close = {
        when (step) {
            VerificationStep.Done, VerificationStep.Failed, is VerificationStep.Cancelled -> flow.dismiss()
            else -> flow.cancel()
        }
        onClose()
    }
    SecurityScaffold("Verify", onBack = close) {
        CenteredColumn {
            when (val s = step) {
                VerificationStep.Idle -> {
                    Text("No verification in progress.")
                    Button(onClick = close) { Text("Close") }
                }
                is VerificationStep.Requesting -> {
                    Waiting(
                        when (val t = s.target) {
                            VerificationTarget.ThisDevice -> if (phoneNotified) {
                                "Nectar on your other phone should show a notification shortly. Tap it to accept. " +
                                    "Or accept in Nectar or Element on any device where you're signed in."
                            } else {
                                "Open Nectar or Element on a device where you're signed in, and accept the " +
                                    "verification request there."
                            }
                            is VerificationTarget.User -> "Waiting for ${t.userId} to accept on their device."
                        },
                    )
                    AskAgain(flow)
                    OutlinedButton(onClick = close) { Text("Cancel") }
                }
                is VerificationStep.Incoming -> {
                    Text("Verification requested", style = MaterialTheme.typography.headlineSmall)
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
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = close) { Text("Ignore") }
                        Button(onClick = flow::accept) { Text("Start") }
                    }
                }
                VerificationStep.Starting -> Waiting("Exchanging keys…")
                is VerificationStep.Compare -> {
                    Text("Compare emojis", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Check these appear in the same order on the other screen.",
                        textAlign = TextAlign.Center,
                    )
                    if (s.emojis.isNotEmpty()) EmojiGrid(s.emojis) else Numbers(s.decimals)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = flow::mismatch) { Text("They don't match") }
                        Button(onClick = flow::confirm) { Text("They match") }
                    }
                }
                VerificationStep.Confirming -> Waiting("Waiting for the other device to confirm…")
                VerificationStep.Done -> {
                    Text("✅", style = MaterialTheme.typography.displayMedium)
                    Text("Verified", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Keys will now be shared with this device. Messages may take a moment to decrypt.",
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = close) { Text("Continue") }
                }
                is VerificationStep.Cancelled -> {
                    Text("Verification cancelled", style = MaterialTheme.typography.headlineSmall)
                    s.reason?.let { Text(it, textAlign = TextAlign.Center) }
                    Button(onClick = close) { Text("Close") }
                }
                VerificationStep.Failed -> {
                    Text("Verification failed", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Try again, or use your recovery key instead.",
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = close) { Text("Close") }
                }
            }
        }
    }
}

@Composable
private fun Waiting(text: String) {
    CircularProgressIndicator()
    Text(text, textAlign = TextAlign.Center)
}

/** Shown when a request goes unanswered: a device that was closed can miss the first one. */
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
    Button(onClick = flow::askAgain) { Text("Ask again") }
}

@Composable
private fun EmojiGrid(emojis: List<SasEmoji>) {
    // 7 emojis: rows of 4 and 3, like Element.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        emojis.chunked(4).forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                row.forEach { e ->
                    Column(
                        Modifier.width(72.dp).padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(e.symbol, style = MaterialTheme.typography.displaySmall)
                        Text(e.description, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun Numbers(values: List<Int>) {
    Text(values.joinToString("   "), style = MaterialTheme.typography.headlineMedium)
}
