package app.nectar.desktop

import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.TrayState
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.PushNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Windows notifications for new messages and invites while Nectar runs
 * (window open or in the tray). They come from sync, through the same
 * MatrixPush.watchSync path Android uses as its push fallback; desktop has
 * no push service, so nothing arrives while Nectar is fully closed.
 */
class DesktopNotifier(
    private val scope: CoroutineScope,
    private val controller: SessionController,
) {
    @Volatile var windowFocused: Boolean = false
    @Volatile var visibleRoomId: String? = null

    private var tray: TrayState? = null
    private val seen = LinkedHashSet<String>()

    fun attach(trayState: TrayState) {
        tray = trayState
        scope.launch {
            var watching: MatrixPush? = null
            controller.push.collect { push ->
                if (push != null && push !== watching) {
                    watching = push
                    push.watchSync { notification, _ -> show(notification) }
                }
                if (controller.state.value is AppState.LoggedOut) synchronized(seen) { seen.clear() }
            }
        }
    }

    private fun show(notification: PushNotification) {
        val tray = tray ?: return
        // The chat is on screen: the message is already visible.
        if (windowFocused && notification.roomId == visibleRoomId) return
        synchronized(seen) {
            if (!seen.add(notification.eventId)) return
            if (seen.size > 500) seen.remove(seen.first())
        }
        val (title, body) = when (notification) {
            is PushNotification.Message -> {
                val title = if (notification.isDirect || notification.roomName == notification.senderName) {
                    notification.senderName
                } else {
                    "${notification.senderName} in ${notification.roomName}"
                }
                title to notification.body
            }
            is PushNotification.Invite ->
                notification.roomName to "${notification.inviterName} invited you" + if (notification.isDirect) " to chat" else ""
            is PushNotification.Fallback -> "Nectar" to "New message"
            is PushNotification.Call -> return
        }
        tray.sendNotification(Notification(title, body, Notification.Type.None))
        // AWT tray balloons can't say which one was clicked; the tray icon
        // opens the window and the chat list shows what's unread.
    }
}
