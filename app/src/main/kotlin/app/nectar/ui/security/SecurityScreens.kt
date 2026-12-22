package app.nectar.ui.security

import app.nectar.ui.components.readableWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.security.DeviceTrust
import app.nectar.core.matrix.security.IdentityReset
import app.nectar.core.matrix.security.KeyStorage
import app.nectar.core.matrix.security.Recovery
import app.nectar.core.matrix.security.ResetApproval
import app.nectar.core.matrix.security.SecurityManager
import kotlinx.coroutines.launch

/** Shared layout for the security screens: top bar, scrolling body. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SecurityScaffold(
    title: String,
    onBack: (() -> Unit)?,
    body: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (onBack != null) {
                        TextButton(onClick = onBack) { Text("←", style = MaterialTheme.typography.titleLarge) }
                    }
                },
                title = { Text(title, maxLines = 1) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                // padding already covers the navigation bar; without this the
                // keyboard padding below would add it a second time.
                .consumeWindowInsets(padding)
                .imePadding()
                .fillMaxSize()
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = body,
        )
    }
}

/**
 * "Confirm it's you": shown after login on an unverified device. Mirrors
 * Element X's choice of another device, recovery key, or reset.
 */
@Composable
internal fun ConfirmIdentityScreen(
    security: SecurityManager,
    onUseAnotherDevice: () -> Unit,
    onEnterRecoveryKey: () -> Unit,
    onReset: () -> Unit,
    onSkip: () -> Unit,
) {
    val state by security.state.collectAsStateWithLifecycle()
    LaunchedEffect(security) { security.refreshOtherDevices() }
    SecurityScaffold("Confirm it's you", onBack = null) {
        if (state.device == DeviceTrust.Verified) {
            Text("This device is verified.", style = MaterialTheme.typography.headlineSmall)
            Text(
                "If some older messages still can't be decrypted, enter your recovery key to fetch their " +
                    "keys from key storage. Messages sent before you joined a chat, or that the sender " +
                    "withheld, can't be recovered.",
            )
            Button(onClick = onEnterRecoveryKey, Modifier.fillMaxWidth()) { Text("Enter recovery key") }
            OutlinedButton(onClick = onSkip, Modifier.fillMaxWidth()) { Text("Done") }
            return@SecurityScaffold
        }
        Text("🔐", style = MaterialTheme.typography.displayMedium)
        Text("Verify this device", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Your messages are end-to-end encrypted. Until you prove this new device is yours, it can't " +
                "get the keys to read them, so they show as \"can't decrypt\".",
        )
        val other = state.hasOtherDevices
        Button(
            onClick = onUseAnotherDevice,
            enabled = other != false,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Use another device") }
        if (other == false) {
            Text(
                "No other signed-in device can verify this one.",
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(
                "Open Element, Nectar or another Matrix app where you're already signed in and compare emojis.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(
            onClick = onEnterRecoveryKey,
            enabled = state.recovery != Recovery.Disabled,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Enter recovery key") }
        if (state.recovery == Recovery.Disabled) {
            Text("Recovery isn't set up for this account.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
            Text("Can't confirm? Reset your identity")
        }
        TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) { Text("Skip for now") }
    }
}

@Composable
internal fun RecoveryKeyScreen(security: SecurityManager, onDone: () -> Unit, onBack: () -> Unit) {
    var key by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    SecurityScaffold("Recovery key", onBack = onBack) {
        Text(
            "Enter the recovery key (48 characters, starting with \"Es\") or the security passphrase you " +
                "saved when you set up recovery, in Element or another app.",
        )
        OutlinedTextField(
            value = key,
            onValueChange = { key = it; error = null },
            label = { Text("Recovery key or passphrase") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            enabled = !busy,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        )
        Button(
            onClick = {
                busy = true
                scope.launch {
                    runCatching { security.recover(key) }
                        .onSuccess { onDone() }
                        .onFailure {
                            error = "That key didn't work. Check it and try again. (${it.message ?: it::class.simpleName})"
                        }
                    busy = false
                }
            },
            enabled = key.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.height(20.dp)) else Text("Continue")
        }
        Text(
            "This unlocks your cross-signing keys, verifies this device, and downloads message keys from " +
                "your key storage.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Generates a new recovery key (first-time setup, or replacing a lost one) and shows it once. */
@Composable
internal fun SetUpRecoveryScreen(
    security: SecurityManager,
    onDone: () -> Unit,
    onBack: () -> Unit,
    change: Boolean = false,
) {
    var progress by remember { mutableStateOf<String?>(null) }
    var key by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    SecurityScaffold(if (change) "Change recovery key" else "Set up recovery", onBack = if (key == null) onBack else null) {
        val generated = key
        if (generated == null) {
            Text(
                if (change) {
                    "Generate a new recovery key. Your old key will stop working."
                } else {
                    "Recovery keeps an encrypted copy of your message keys on your server. With the recovery " +
                        "key you can read your history on a new device, even if you lose this one."
                },
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    error = null
                    progress = "Starting…"
                    scope.launch {
                        runCatching {
                            if (change) {
                                security.changeRecoveryKey()
                            } else {
                                security.enableRecovery { p -> progress = p }
                            }
                        }
                            .onSuccess { key = it }
                            .onFailure { error = "Couldn't set up recovery: ${it.message ?: it::class.simpleName}" }
                        progress = null
                    }
                },
                enabled = progress == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(progress ?: "Generate recovery key") }
        } else {
            Text("Save your recovery key", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Store it in a password manager or somewhere safe. Anyone with it can read your encrypted " +
                    "messages; without it, and without another device, you can't.",
            )
            Card(Modifier.fillMaxWidth()) {
                Text(
                    generated,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            OutlinedButton(onClick = { copy(context, generated) }, Modifier.fillMaxWidth()) { Text("Copy") }
            Button(onClick = onDone, Modifier.fillMaxWidth()) { Text("I've saved it") }
        }
    }
}

/**
 * Last resort: new cryptographic identity. Old history becomes unreadable
 * and contacts are warned the identity changed.
 */
@Composable
internal fun ResetIdentityScreen(security: SecurityManager, onDone: () -> Unit, onBack: () -> Unit) {
    var reset by remember { mutableStateOf<IdentityReset?>(null) }
    var password by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmStart by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cancelAndBack: () -> Unit = {
        reset?.let { r -> scope.launch { r.cancel() } }
        reset = null
        onBack()
    }

    fun finish(pw: String?) {
        val r = reset ?: return
        busy = true
        error = null
        scope.launch {
            runCatching { r.confirm(pw) }
                .onSuccess { onDone() }
                .onFailure { error = "Reset failed: ${it.message ?: it::class.simpleName}" }
            busy = false
        }
    }

    if (confirmStart) {
        AlertDialog(
            onDismissRequest = { confirmStart = false },
            title = { Text("Reset your identity?") },
            text = { Text("You can't undo this. Messages you can't already read on another device will be lost.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStart = false
                    busy = true
                    scope.launch {
                        runCatching { security.startIdentityReset() }
                            .onSuccess { r ->
                                if (r == null) {
                                    onDone()
                                } else {
                                    reset = r
                                    (r.approval as? ResetApproval.Browser)?.let { openBrowser(context, it.url) }
                                }
                            }
                            .onFailure { error = "Couldn't start the reset: ${it.message ?: it::class.simpleName}" }
                        busy = false
                    }
                }) { Text("Reset", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmStart = false }) { Text("Cancel") } },
        )
    }

    SecurityScaffold("Reset identity", onBack = cancelAndBack) {
        when (val approval = reset?.approval) {
            null -> {
                Text("Only do this if you have no other device and no recovery key.", style = MaterialTheme.typography.titleMedium)
                Text(
                    "• You'll get a new cryptographic identity and this device becomes verified.\n" +
                        "• Encrypted history that only lived on your old devices becomes unreadable.\n" +
                        "• People who verified you will see a warning that your identity changed.\n" +
                        "• Your chats, contacts and bridges stay as they are.",
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = { confirmStart = true },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "Starting…" else "Continue with reset") }
            }
            ResetApproval.Password -> {
                Text("Enter your account password to confirm.")
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = { finish(password) },
                    enabled = password.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "Resetting…" else "Reset identity") }
            }
            is ResetApproval.Browser -> {
                Text(
                    "Your server asks you to approve the reset in the browser. Approve it there, then come " +
                        "back and tap Finish.",
                )
                OutlinedButton(onClick = { openBrowser(context, approval.url) }, Modifier.fillMaxWidth()) {
                    Text("Open browser again")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = { finish(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "Resetting…" else "Finish")
                }
            }
        }
    }
}

/**
 * Settings → Security & encryption. Entry point for the Settings screen.
 * Hosts its own sub-screens (recovery key, verification, reset).
 */
@Composable
fun SecuritySettingsScreen(session: MatrixSession, onBack: () -> Unit) {
    var route by rememberSaveable { mutableStateOf(SecurityRoute.Settings) }
    SecurityFlow(
        session = session,
        route = route,
        onNavigate = { route = it },
        onClose = { if (route == SecurityRoute.Settings) onBack() else route = SecurityRoute.Settings },
    )
}

@Composable
internal fun SecuritySettingsContent(
    session: MatrixSession,
    onNavigate: (SecurityRoute) -> Unit,
    onBack: () -> Unit,
) {
    val security = session.security
    val state by security.state.collectAsStateWithLifecycle()
    val fingerprint by produceState<String?>(null, security) { value = security.deviceFingerprint() }
    var changeKey by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (changeKey) {
        SetUpRecoveryScreen(security, onDone = { changeKey = false }, onBack = { changeKey = false }, change = true)
        return
    }
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Turn off key storage?") },
            text = {
                Text(
                    "Your message keys will be deleted from the server and your recovery key will stop " +
                        "working. New devices won't be able to read your history.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmOff = false
                    scope.launch { runCatching { security.turnOffKeyStorage() } }
                }) { Text("Turn off", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
        )
    }

    SecurityScaffold("Security & encryption", onBack = onBack) {
        StatusCard(
            title = "This device",
            status = when (state.device) {
                DeviceTrust.Verified -> "✅ Verified"
                DeviceTrust.Unverified -> "⚠️ Not verified: encrypted messages may not decrypt"
                DeviceTrust.Unknown -> "Checking…"
            },
            detail = listOfNotNull(
                security.deviceId()?.let { "Device ID: $it" },
                fingerprint?.let { "Fingerprint: $it" },
            ).joinToString("\n").ifBlank { null },
        ) {
            if (state.device != DeviceTrust.Verified) {
                Button(onClick = { onNavigate(SecurityRoute.ConfirmIdentity) }) { Text("Verify this device") }
            }
        }
        StatusCard(
            title = "Recovery",
            status = when (state.recovery) {
                Recovery.Enabled -> "✅ Set up"
                Recovery.Incomplete -> "⚠️ Out of sync on this device"
                Recovery.Disabled -> "Not set up"
                Recovery.Unknown -> "Checking…"
            },
            detail = "Your recovery key unlocks your encrypted history on new devices.",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state.recovery) {
                    Recovery.Disabled -> Button(onClick = { onNavigate(SecurityRoute.SetUpRecovery) }) { Text("Set up") }
                    Recovery.Incomplete -> Button(onClick = { onNavigate(SecurityRoute.RecoveryKey) }) { Text("Enter key") }
                    Recovery.Enabled -> {
                        OutlinedButton(onClick = { onNavigate(SecurityRoute.RecoveryKey) }) { Text("Enter key") }
                        OutlinedButton(onClick = { changeKey = true }) { Text("Change key") }
                    }
                    Recovery.Unknown -> Unit
                }
            }
        }
        StatusCard(
            title = "Key storage",
            status = when (state.keyStorage) {
                KeyStorage.On -> "✅ On"
                KeyStorage.Off -> "Off"
                KeyStorage.Busy -> "Updating…"
                KeyStorage.Unknown -> "Checking…"
            },
            detail = "An encrypted backup of your message keys on your homeserver.",
        ) {
            if (state.keyStorage == KeyStorage.On) {
                OutlinedButton(onClick = { confirmOff = true }) { Text("Turn off") }
            }
        }
        StatusCard(
            title = "Messages on this phone",
            status = if (session.storageEncrypted) "✅ Encrypted" else "Protected by Android only",
            detail = if (session.storageEncrypted) {
                "With a key held in Android's secure storage."
            } else {
                "To encrypt them with their own key as well, sign out and sign in again. " +
                    "Have your recovery key ready, or another verified device."
            },
        ) {}
        Text(
            "Verify a contact from their chat to compare emoji with them, like Signal's safety numbers.",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = { onNavigate(SecurityRoute.Reset) }) {
            Text("Reset cryptographic identity", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun StatusCard(
    title: String,
    status: String,
    detail: String?,
    actions: @Composable () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(status, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            actions()
        }
    }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Recovery key", text))
}

private fun openBrowser(context: Context, url: String) {
    runCatching { CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url)) }
}

@Composable
internal fun CenteredColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}
