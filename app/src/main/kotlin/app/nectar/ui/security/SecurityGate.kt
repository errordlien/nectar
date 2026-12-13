package app.nectar.ui.security

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.security.VerificationStep
import app.nectar.core.matrix.timeline.UtdReason

/** Opens the security screens from anywhere in the signed-in UI (e.g. a message that can't be decrypted). */
class SecurityActions(
    val openVerification: () -> Unit,
    val openSettings: () -> Unit,
    val verifyUser: (userId: String) -> Unit,
)

val LocalSecurityActions = staticCompositionLocalOf<SecurityActions?> { null }

/** Where the security flow is. Saved as a string so it survives rotation. */
internal enum class SecurityRoute { None, ConfirmIdentity, RecoveryKey, Reset, SetUpRecovery, Verify, Settings }

/**
 * Wraps the signed-in UI with Nectar's encryption prompts, following Element
 * X's post-login flow:
 *
 * - An unverified device gets a full-screen "Confirm it's you" prompt
 *   (another device, recovery key, or reset), which can be skipped.
 * - Verification requests from the user's other devices pop up anywhere.
 * - A banner asks to set up recovery, or to enter the recovery key when key
 *   storage is out of sync.
 */
@Composable
fun SecurityGate(session: MatrixSession, content: @Composable () -> Unit) {
    val security = session.security
    val state by security.state.collectAsStateWithLifecycle()
    val step by security.verification.step.collectAsStateWithLifecycle()
    var route by rememberSaveable { mutableStateOf(SecurityRoute.None) }
    var bannerDismissed by rememberSaveable { mutableStateOf(false) }

    val actions = remember(security) {
        SecurityActions(
            openVerification = { route = SecurityRoute.ConfirmIdentity },
            openSettings = { route = SecurityRoute.Settings },
            verifyUser = { userId ->
                security.verification.verifyUser(userId)
                route = SecurityRoute.Verify
            },
        )
    }

    // A verification in progress (including one another device asked for)
    // stays on screen until it's finished and dismissed.
    val effective = when {
        step !is VerificationStep.Idle -> SecurityRoute.Verify
        route != SecurityRoute.None -> route
        state.needsVerification -> SecurityRoute.ConfirmIdentity
        else -> SecurityRoute.None
    }

    if (effective != SecurityRoute.None) {
        Surface(Modifier.fillMaxSize()) {
            SecurityFlow(
                session = session,
                route = effective,
                onNavigate = { route = it },
                onClose = {
                    if (effective == SecurityRoute.ConfirmIdentity && state.needsVerification) security.skipPrompt()
                    route = SecurityRoute.None
                },
            )
        }
        return
    }

    val banner = when {
        bannerDismissed -> null
        state.recoveryOutOfSync -> Banner(
            "Your key storage is out of sync. Enter your recovery key to read older messages.",
            "Enter key",
            SecurityRoute.RecoveryKey,
        )
        state.recoveryMissing -> Banner(
            "Set up recovery so you can read your messages if you lose this phone.",
            "Set up",
            SecurityRoute.SetUpRecovery,
        )
        state.promptSkipped -> Banner(
            "This device isn't verified, so encrypted messages may not decrypt.",
            "Verify",
            SecurityRoute.ConfirmIdentity,
        )
        else -> null
    }

    CompositionLocalProvider(LocalSecurityActions provides actions) {
        Column(Modifier.fillMaxSize()) {
            if (banner != null) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(banner.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { route = banner.route }) { Text(banner.action) }
                        TextButton(onClick = { bannerDismissed = true }) { Text("✕") }
                    }
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .then(if (banner != null) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
            ) {
                content()
            }
        }
    }
}

private class Banner(val text: String, val action: String, val route: SecurityRoute)

/** The security screen for [route]. Back goes to the previous logical step or closes. */
@Composable
internal fun SecurityFlow(
    session: MatrixSession,
    route: SecurityRoute,
    onNavigate: (SecurityRoute) -> Unit,
    onClose: () -> Unit,
) {
    val security = session.security
    BackHandler { onClose() }
    when (route) {
        SecurityRoute.None -> Unit
        SecurityRoute.ConfirmIdentity -> ConfirmIdentityScreen(
            security = security,
            onUseAnotherDevice = {
                security.verification.verifyThisDevice()
                onNavigate(SecurityRoute.Verify)
            },
            onEnterRecoveryKey = { onNavigate(SecurityRoute.RecoveryKey) },
            onReset = { onNavigate(SecurityRoute.Reset) },
            onSkip = onClose,
        )
        SecurityRoute.RecoveryKey -> RecoveryKeyScreen(security, onDone = onClose, onBack = onClose)
        SecurityRoute.Reset -> ResetIdentityScreen(security, onDone = onClose, onBack = onClose)
        SecurityRoute.SetUpRecovery -> SetUpRecoveryScreen(security, onDone = onClose, onBack = onClose)
        SecurityRoute.Verify -> VerificationScreen(security.verification, onClose = onClose)
        SecurityRoute.Settings -> SecuritySettingsContent(session, onNavigate = onNavigate, onBack = onClose)
    }
}

/**
 * Body of a message that couldn't be decrypted: the reason, and a "Verify to
 * decrypt" action when verifying this device could help.
 */
@Composable
fun UnableToDecryptContent(reason: UtdReason) {
    val actions = LocalSecurityActions.current
    Column {
        Text("🔒 ${reason.explanation}", fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodyMedium)
        if (reason.fixedByVerifying && actions != null) {
            Text(
                "Verify to decrypt",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable { actions.openVerification() },
            )
        }
    }
}
