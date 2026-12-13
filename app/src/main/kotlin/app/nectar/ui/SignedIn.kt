package app.nectar.ui

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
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
import app.nectar.core.matrix.MatrixSession
import app.nectar.ui.conversation.ConversationScreen
import app.nectar.ui.conversation.ConversationViewModel
import app.nectar.ui.media.LocalMediaLoader
import app.nectar.ui.rooms.RoomListScreen
import app.nectar.ui.scheduled.ScheduledScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Signed-in shell: the chat list, or one open conversation on top of it.
 * Navigation is a single saveable room id for now; a nav library can replace
 * it when there are more destinations (contacts).
 */
@Composable
fun SignedInRoot(state: AppState.LoggedIn, session: MatrixSession?, onLogout: () -> Unit) {
    if (session == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var openRoomId by rememberSaveable { mutableStateOf<String?>(null) }
    // Scheduled messages sit on top of whichever screen opened them.
    var showScheduled by rememberSaveable { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as Application
    val conversations = viewModel { ConversationViewModel(app) }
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
                scheduledCount = session.scheduler.messages.collectAsStateWithLifecycle().value.size,
                onOpenRoom = { openRoomId = it },
                onOpenScheduled = { showScheduled = true },
                onLogout = onLogout,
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
