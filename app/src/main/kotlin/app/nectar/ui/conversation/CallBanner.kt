package app.nectar.ui.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.calls.matrix.MatrixCallController
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.MatrixCalls
import app.nectar.core.matrix.calls.RoomCall
import kotlinx.coroutines.flow.catch

/** Shown at the top of a chat while there's a Matrix call in it: join it, or go back to it. */
@Composable
fun CallBanner(calls: MatrixCalls, controller: MatrixCallController, chat: ChatKey) {
    val context = LocalContext.current
    val current by controller.current.collectAsStateWithLifecycle()
    val ongoing by remember(calls, chat) {
        calls.callIn(chat.roomId).catch { emit(RoomCall.None) }
    }.collectAsStateWithLifecycle(RoomCall.None)
    val mine = current?.chat == chat
    if (!mine && !ongoing.active) return

    fun open(video: Boolean) = context.startActivity(MatrixCallController.intent(context, chat, video))

    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Call, null, Modifier.size(18.dp))
            val people = ongoing.participants.distinct().size
            Text(
                when {
                    mine -> "You're in this call"
                    people == 1 -> "Call in progress, 1 person"
                    else -> "Call in progress, $people people"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (mine) {
                TextButton(onClick = { open(video = false) }) { Text("Return") }
            } else {
                IconButton(onClick = { open(video = true) }) { Icon(Icons.Outlined.Videocam, "Join with video") }
                TextButton(onClick = { open(video = false) }) { Text("Join") }
            }
        }
    }
}
