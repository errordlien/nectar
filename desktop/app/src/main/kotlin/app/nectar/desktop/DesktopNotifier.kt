package app.nectar.desktop

import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.TrayState
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.PushNotification
import java.awt.SystemTray
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Windows notifications for new messages and invites while Nectar runs
 * (window open or in the tray). They come from sync, through the same
 * MatrixPush.watchSync path Android uses as its push fallback; desktop has
 * no push service, so nothing arrives while Nectar is fully closed.
 *
 * Like Android, events older than the last one notified (and anything over
 * [LOOKBACK_MS] old) are skipped, so starting Nectar doesn't replay a burst
 * of old messages as pop-ups.
 */
class DesktopNotifier(
    private val scope: CoroutineScope,
    private val controller: SessionController,
    dataDir: File,
) {
    @Volatile var windowFocused: Boolean = false
        set(value) {
            field = value
            // Looking at Nectar counts as having seen what popped up.
            if (value) pendingRoom = null
        }
    @Volatile var visibleRoomIds: Set<String> = emptySet()

    /** False when Windows has no notification area, so pop-ups can't show at all. */
    val supported: Boolean = runCatching { SystemTray.isSupported() }.getOrDefault(false)

    private var tray: TrayState? = null
    private val seen = LinkedHashSet<String>()
    private val watermarkFile = File(dataDir, "notified-until")

    /** The chat of the latest pop-up not yet looked at; a click on the tray opens it. */
    @Volatile private var pendingRoom: String? = null

    private val _openRequests = MutableStateFlow<String?>(null)
    /** A chat to open because its notification was clicked; the UI calls [consumeOpenRequest]. */
    val openRequests: StateFlow<String?> = _openRequests.asStateFlow()

    fun attach(trayState: TrayState) {
        tray = trayState
        scope.launch {
            var watching: MatrixPush? = null
            controller.push.collect { push ->
                if (push != null && push !== watching) {
                    watching = push
                    watch(push)
                }
                if (controller.state.value is AppState.LoggedOut) synchronized(seen) { seen.clear() }
            }
        }
    }

    private suspend fun watch(push: MatrixPush) {
        val now = System.currentTimeMillis()
        val since = maxOf(readWatermark(), now - LOOKBACK_MS)
        var newest = since
        runCatching {
            push.watchSync { notification, timestamp ->
                val ts = timestamp ?: System.currentTimeMillis()
                if (ts <= since) return@watchSync
                synchronized(this) {
                    if (ts > newest) {
                        newest = ts
                        writeWatermark(ts)
                    }
                }
                // Reading the room's tag is a store read: keep it off the SDK's callback thread.
                scope.launch {
                    val low = runCatching { push.isLowPriority(notification.roomId) }.getOrNull() == true
                    show(notification, lowPriority = low)
                }
            }
        }
    }

    /**
     * Called by the tray icon's action, which on Windows fires both for a
     * click on the pop-up and a double-click on the icon. Either way, the
     * chat that last notified is the one worth opening.
     */
    fun onTrayAction() {
        pendingRoom?.let { _openRequests.value = it }
        pendingRoom = null
    }

    /** Opens a chat in the window, as if its notification was clicked. */
    fun openRoom(roomId: String) {
        _openRequests.value = roomId
    }

    fun consumeOpenRequest() {
        _openRequests.value = null
    }

    /** A pop-up that doesn't depend on any message, to check Windows shows Nectar's notifications. */
    fun sendTest(): Boolean {
        val tray = tray ?: return false
        if (!supported) return false
        tray.sendNotification(
            Notification(
                "Nectar notifications work",
                "New messages pop up like this while Nectar is open or in the tray.",
                Notification.Type.Info,
            ),
        )
        return true
    }

    /** A pop-up about Nectar itself; clicking it opens the window. */
    fun showAppNotice(title: String, body: String) {
        tray?.sendNotification(Notification(title, body, Notification.Type.None))
    }

    private fun show(notification: PushNotification, lowPriority: Boolean) {
        val tray = tray ?: return
        // The chat is on screen: the message is already visible.
        if (windowFocused && notification.roomId in visibleRoomIds) return
        // Windows plays its sound for every tray pop-up and can't be told not
        // to, so low-priority chats (silent on Android) stay unread in the list
        // without popping up.
        if (lowPriority && notification !is PushNotification.Invite) return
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
        pendingRoom = notification.roomId
        tray.sendNotification(Notification(title, body, Notification.Type.None))
    }

    private fun readWatermark(): Long =
        runCatching { watermarkFile.readText().trim().toLong() }.getOrDefault(0L)

    private fun writeWatermark(ts: Long) {
        runCatching { watermarkFile.writeText(ts.toString()) }
    }

    private companion object {
        /** Never pop up anything older than this, even after a long time closed. */
        const val LOOKBACK_MS = 6 * 60 * 60 * 1000L
    }
}
