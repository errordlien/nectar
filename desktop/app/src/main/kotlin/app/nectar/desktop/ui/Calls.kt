package app.nectar.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.calls.MatrixCalls
import app.nectar.core.matrix.calls.RoomCall
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.desktop.CallProblem
import app.nectar.desktop.DesktopCalls
import app.nectar.desktop.media.Ringtone
import kotlinx.coroutines.flow.catch

val LocalDesktopCalls = staticCompositionLocalOf<DesktopCalls?> { null }

/** Voice and video call buttons, on chats with someone on Matrix itself. */
@Composable
fun CallButtons(session: MatrixSession, item: ChatListItem) {
    val calls = LocalDesktopCalls.current ?: return
    val room = remember(item) { MatrixCalls.roomFor(item, session.userId) } ?: return
    val current by calls.current.collectAsState()
    val dark = isSystemInDarkTheme()
    if (current?.roomId == room.roomId) return // The banner has "Hang up".
    RailTooltip("Voice call") {
        IconButton(onClick = { calls.start(room.roomId, video = false, dark = dark) }) { Icon(Icons.Default.Call, "Voice call") }
    }
    RailTooltip("Video call") {
        IconButton(onClick = { calls.start(room.roomId, video = true, dark = dark) }) { Icon(Icons.Default.Videocam, "Video call") }
    }
}

/** Under the header while there's a call in this chat: join it, or leave it. */
@Composable
fun CallBanner(session: MatrixSession, item: ChatListItem) {
    val calls = LocalDesktopCalls.current ?: return
    val roomId = remember(item) { MatrixCalls.roomFor(item, session.userId) }?.roomId ?: return
    val current by calls.current.collectAsState()
    val ongoing by remember(session, roomId) {
        session.matrixCalls.callIn(roomId).catch { emit(RoomCall.None) }
    }.collectAsState(RoomCall.None)
    val dark = isSystemInDarkTheme()
    val mine = current?.takeIf { it.roomId == roomId }
    if (mine == null && !ongoing.active) return
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Call, null, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            val people = ongoing.participants.distinct().size
            Text(
                when {
                    mine != null && mine.joined -> "You're in this call. It's in its own window."
                    mine != null -> "Opening the call window…"
                    people == 1 -> "Call in progress, 1 person"
                    else -> "Call in progress, $people people"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (mine != null) {
                TextButton(onClick = calls::hangUp) { Text("Hang up", color = MaterialTheme.colorScheme.error) }
            } else {
                TextButton(onClick = { calls.start(roomId, video = false, dark = dark) }) { Text("Join") }
                TextButton(onClick = { calls.start(roomId, video = true, dark = dark) }) { Text("Join with video") }
            }
        }
    }
}

/** Why a call didn't start. */
@Composable
fun CallProblemDialog(calls: DesktopCalls) {
    val problem by calls.problem.collectAsState()
    val dark = isSystemInDarkTheme()
    when (val p = problem) {
        null -> Unit
        is CallProblem.Message -> AlertDialog(
            onDismissRequest = calls::dismissProblem,
            title = { Text("Call") },
            text = { Text(p.text) },
            confirmButton = { TextButton(onClick = calls::dismissProblem) { Text("OK") } },
        )
        is CallProblem.NeedsPermission -> AlertDialog(
            onDismissRequest = calls::dismissProblem,
            title = { Text("Let everyone here join calls?") },
            text = { Text("This group only lets admins join calls. You can open them to every member. Nothing else about the group changes.") },
            confirmButton = { TextButton(onClick = { calls.allowAndStart(p, dark) }) { Text("Allow and call") } },
            dismissButton = { TextButton(onClick = calls::dismissProblem) { Text("Cancel") } },
        )
    }
}

/** A small window over everything else while someone calls you on Matrix. */
@Composable
fun IncomingCallWindow(calls: DesktopCalls, icon: Painter) {
    val ringing by calls.ringing.collectAsState()
    val ring = ringing ?: return
    DisposableEffect(ring.eventId) {
        val ringtone = Ringtone().apply { start() }
        onDispose { ringtone.stop() }
    }
    Window(
        onCloseRequest = { calls.decline(ring) },
        title = "Incoming call",
        icon = icon,
        resizable = false,
        alwaysOnTop = true,
        state = rememberWindowState(size = DpSize(420.dp, 220.dp), position = WindowPosition(Alignment.BottomEnd)),
    ) {
        NectarTheme {
            val dark = isSystemInDarkTheme()
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text(ring.callerName, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            (if (ring.isVideo) "Video call" else "Voice call") + if (ring.isDirect) "" else " in ${ring.roomName}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { calls.decline(ring) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) { ButtonLabel(Icons.Default.CallEnd, "Decline") }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { calls.answer(ring, video = false, dark = dark) }) { ButtonLabel(Icons.Default.Call, "Answer") }
                        if (ring.isVideo) {
                            Button(onClick = { calls.answer(ring, video = true, dark = dark) }) { ButtonLabel(Icons.Default.Videocam, "Video") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(text, maxLines = 1)
}
