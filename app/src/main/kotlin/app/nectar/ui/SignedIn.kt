package app.nectar.ui

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import org.matrix.rustcomponents.sdk.SyncServiceState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.nectar.AppState
import app.nectar.NectarApplication
import app.nectar.core.matrix.MatrixSession
import app.nectar.ui.conversation.ConversationScreen
import app.nectar.ui.conversation.ConversationViewModel
import app.nectar.ui.media.LocalMediaLoader
import app.nectar.ui.push.NotificationsDialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.nectar.ui.rooms.RoomListScreen
import app.nectar.ui.scheduled.ScheduledScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Signed-in shell: the chat list, or one open conversation on top of it.
 * Navigation is a single saveable room id for now; a nav library can replace
 * it when there are more destinations (contacts).
 */
@Composable
fun SignedInRoot(
    state: AppState.LoggedIn,
    session: MatrixSession?,
    onLogout: (force: Boolean) -> Unit,
    onDismissLogoutWarning: () -> Unit,
) {
    if (state.unsentScheduledOnLogout > 0) {
        val n = state.unsentScheduledOnLogout
        AlertDialog(
            onDismissRequest = onDismissLogoutWarning,
            title = { Text("Scheduled messages still pending") },
            text = {
                Text(
                    "$n scheduled ${if (n == 1) "message is" else "messages are"} held by your server and " +
                        "couldn't be cancelled (are you offline?). If you sign out now, " +
                        "${if (n == 1) "it" else "they"} will still be sent.",
                )
            },
            confirmButton = { TextButton(onClick = { onLogout(true) }) { Text("Sign out anyway") } },
            dismissButton = { TextButton(onClick = onDismissLogoutWarning) { Text("Stay signed in") } },
        )
    }
    if (session == null) {
        StartingUp(state, onLogout = { onLogout(false) })
        return
    }
    var openRoomId by rememberSaveable { mutableStateOf<String?>(null) }
    // Scheduled messages sit on top of whichever screen opened them.
    var showScheduled by rememberSaveable { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as Application
    val conversations = viewModel { ConversationViewModel(app) }
    // "Message" on an incoming-call screen asks to open that chat.
    LaunchedEffect(Unit) {
        (app as NectarApplication).roomRequests.collect { openRoomId = it }
    }
    // The chat on screen doesn't notify, and opening it clears its notifications.
    LifecycleResumeEffect(openRoomId) {
        (app as NectarApplication).visibleRoomId = openRoomId
        onPauseOrDispose { (app as NectarApplication).visibleRoomId = null }
    }
    var showNotifications by rememberSaveable { mutableStateOf(false) }
    if (showNotifications) {
        NotificationsDialog((app as NectarApplication).pushManager, onDismiss = { showNotifications = false })
    }
    LaunchedEffect(session, openRoomId) {
        val roomId = openRoomId
        if (roomId != null) conversations.open(session, roomId) else conversations.closeConversation()
    }

    CompositionLocalProvider(LocalMediaLoader provides session.media) {
        val roomId = openRoomId
        when {
            showScheduled -> {
                BackHandler { showScheduled = false }
                ScheduledScreen(session.scheduler, roomId = roomId, onBack = { showScheduled = false })
            }
            roomId == null -> RoomListScreen(
                account = state,
                rooms = session.rooms,
                contacts = session.contacts,
                scheduledCount = session.scheduler.messages.collectAsStateWithLifecycle().value.size,
                onOpenRoom = { openRoomId = it },
                onOpenScheduled = { showScheduled = true },
                onOpenNotifications = { showNotifications = true },
                onLogout = { onLogout(false) },
            )
            else -> {
                BackHandler { openRoomId = null }
                ConversationScreen(
                    conversations,
                    onBack = { openRoomId = null },
                    onOpenScheduled = { showScheduled = true },
                )
            }
        }
    }
}

/** Shown until the chat list is ready; offers sign-out if start-up failed. */
@Composable
private fun StartingUp(state: AppState.LoggedIn, onLogout: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.syncState == SyncServiceState.ERROR) {
            Text("Couldn't start syncing with ${state.homeserver}.", style = MaterialTheme.typography.titleMedium)
            Text(
                "Restart the app to try again, or sign out and back in.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            CircularProgressIndicator()
        }
        OutlinedButton(onClick = onLogout, enabled = !state.signingOut) {
            Text(if (state.signingOut) "Signing out…" else "Sign out")
        }
    }
}
