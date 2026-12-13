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
import androidx.compose.material3.CircularProgressIndicator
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
import app.nectar.ui.rooms.RoomListScreen

/**
 * Signed-in shell: the chat list, or one open conversation on top of it.
 * Navigation is a single saveable room id for now; a nav library can replace
 * it when there are more destinations (contacts, scheduled messages).
 */
@Composable
fun SignedInRoot(state: AppState.LoggedIn, session: MatrixSession?, onLogout: () -> Unit) {
    if (session == null) {
        StartingUp(state, onLogout)
        return
    }
    var openRoomId by rememberSaveable { mutableStateOf<String?>(null) }
    val app = LocalContext.current.applicationContext as Application
    val conversations = viewModel { ConversationViewModel(app) }
    // "Message" on an incoming-call screen asks to open that chat.
    LaunchedEffect(Unit) {
        (app as NectarApplication).roomRequests.collect { openRoomId = it }
    }
    LaunchedEffect(session, openRoomId) {
        val roomId = openRoomId
        if (roomId != null) conversations.open(session, roomId) else conversations.closeConversation()
    }

    CompositionLocalProvider(LocalMediaLoader provides session.media) {
        val roomId = openRoomId
        if (roomId == null) {
            RoomListScreen(
                account = state,
                rooms = session.rooms,
                onOpenRoom = { openRoomId = it },
                onLogout = onLogout,
            )
        } else {
            BackHandler { openRoomId = null }
            ConversationScreen(conversations, onBack = { openRoomId = null })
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
