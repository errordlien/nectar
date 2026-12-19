package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.security.DeviceTrust
import app.nectar.core.matrix.security.VerificationStep

@Composable
fun NectarDesktopApp(controller: SessionController, onVisibleRoomChanged: (String?) -> Unit) {
    val state by controller.state.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val s = state) {
            AppState.Loading -> Centered { CircularProgressIndicator() }
            is AppState.LoggedOut -> LoginScreen(s, controller)
            is AppState.LoggedIn -> {
                val session by controller.session.collectAsState()
                val current = session
                if (current == null) {
                    Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text("Connecting to ${s.homeserver}…")
                        }
                    }
                } else {
                    SignedIn(s, current, controller, onVisibleRoomChanged)
                }
                LogoutWarning(s, controller)
            }
        }
    }
}

@Composable
private fun SignedIn(
    state: AppState.LoggedIn,
    session: MatrixSession,
    controller: SessionController,
    onVisibleRoomChanged: (String?) -> Unit,
) {
    var selected by remember(session) { mutableStateOf<ChatListItem?>(null) }
    var showScheduled by remember { mutableStateOf(false) }
    var showRecovery by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val security by session.security.state.collectAsState()
    val verifyStep by session.security.verification.step.collectAsState()
    // Ask once per run, like Android's "Confirm it's you"; "Later" hides it.
    LaunchedEffect(security.needsVerification) { if (security.needsVerification) showConfirm = true }
    LaunchedEffect(showConfirm) { if (showConfirm) session.security.refreshOtherDevices() }
    LaunchedEffect(selected?.primary?.roomId) { onVisibleRoomChanged(selected?.primary?.roomId) }

    Column(Modifier.fillMaxSize()) {
        SecurityBanner(session, onVerify = { showConfirm = true })
        Row(Modifier.fillMaxSize()) {
            ChatListPane(
                state = state,
                session = session,
                selectedKey = selected?.key,
                onSelect = { selected = it },
                onShowScheduled = { showScheduled = true },
                onVerify = { showConfirm = true },
                onSignOut = { controller.logout() },
                modifier = Modifier.width(360.dp).fillMaxHeight(),
            )
            VerticalDivider()
            Box(Modifier.weight(1f).fillMaxHeight()) {
                val item = selected
                if (item == null) {
                    Centered {
                        Text(
                            "Pick a chat on the left.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    ConversationPane(session, item, onRoomChanged = onVisibleRoomChanged)
                }
            }
        }
    }
    if (showScheduled) ScheduledDialog(session, onDismiss = { showScheduled = false })
    if (showConfirm && security.device != DeviceTrust.Verified && verifyStep is VerificationStep.Idle && !showRecovery) {
        ConfirmIdentityDialog(
            hasOtherDevices = security.hasOtherDevices,
            onVerifyWithDevice = {
                showConfirm = false
                session.security.verification.verifyThisDevice()
            },
            onEnterRecoveryKey = { showConfirm = false; showRecovery = true },
            onDismiss = { showConfirm = false; session.security.skipPrompt() },
        )
    }
    if (showRecovery) RecoveryKeyDialog(session, onDismiss = { showRecovery = false })
    // Also pops up when another device asks to verify this PC.
    VerificationDialog(session.security.verification)
}

@Composable
private fun LogoutWarning(state: AppState.LoggedIn, controller: SessionController) {
    if (state.unsentScheduledOnLogout == 0) return
    AlertDialog(
        onDismissRequest = controller::dismissLogoutWarning,
        title = { Text("Scheduled messages couldn't be cancelled") },
        text = {
            Text(
                "${state.unsentScheduledOnLogout} scheduled message(s) are held by your server and couldn't be " +
                    "cancelled, probably because you're offline. If you sign out now they'll still be sent.",
            )
        },
        confirmButton = { TextButton(onClick = { controller.logout(force = true) }) { Text("Sign out anyway") } },
        dismissButton = { TextButton(onClick = controller::dismissLogoutWarning) { Text("Stay signed in") } },
    )
}

@Composable
fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}
