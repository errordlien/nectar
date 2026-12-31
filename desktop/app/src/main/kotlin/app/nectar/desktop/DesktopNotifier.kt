package app.nectar.desktop

import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.TrayState
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.profiles.ProfileSwitcher
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.PushNotification
import app.nectar.core.matrix.security.VerificationStep
import java.awt.SystemTray
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A chat to open on screen, in the profile that shows it (null: whichever is on screen). */
class OpenChat(val chat: ChatKey, val profileId: String?)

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
    private val accounts: Accounts,
    private val profiles: ProfileSwitcher,
    private val dataDir: File,
) {
    @Volatile var windowFocused: Boolean = false
        set(value) {
            field = value
            // Looking at Nectar counts as having seen what popped up.
            if (value) {
                pendingChat = null
                pendingAccount = null
            }
        }
    @Volatile var visibleChats: Set<ChatKey> = emptySet()

    /** False when Windows has no notification area, so pop-ups can't show at all. */
    val supported: Boolean = runCatching { SystemTray.isSupported() }.getOrDefault(false)

    private var tray: TrayState? = null
    private val seen = LinkedHashSet<String>()
    private val watermarks = ConcurrentHashMap<String, Long>()

    /** The chat of the latest pop-up not yet looked at; a click on the tray opens it. */
    @Volatile private var pendingChat: ChatKey? = null

    /** The account another device last asked to be verified for; a click on the tray shows it. */
    @Volatile private var pendingAccount: String? = null

    private val _openRequests = MutableStateFlow<OpenChat?>(null)
    /** A chat to open because its notification was clicked; the UI calls [consumeOpenRequest]. */
    val openRequests: StateFlow<OpenChat?> = _openRequests.asStateFlow()

    fun attach(trayState: TrayState) {
        tray = trayState
        scope.launch {
            accounts.forEach { slot -> slot.controller.push.filterNotNull().collect { watch(slot, it) } }
        }
        scope.launch {
            accounts.forEach { slot ->
                slot.session.filterNotNull().collectLatest { session ->
                    session.security.verification.step.map { it as? VerificationStep.Incoming }.distinctUntilChanged()
                        .filterNotNull().collect { askToVerify(slot, session.userId, it) }
                }
            }
        }
        scope.launch {
            accounts.signedOut.collect { gone ->
                watermarks.remove(gone.slotId)
                watermarkFile(gone.slotId).delete()
                pendingChat?.let { if (it.accountId == gone.userId) pendingChat = null }
            }
        }
    }

    private suspend fun watch(slot: AccountSlot, push: MatrixPush) {
        val now = System.currentTimeMillis()
        val since = maxOf(readWatermark(slot.id), now - LOOKBACK_MS)
        var newest = since
        runCatching {
            push.watchSync { notification, timestamp ->
                val ts = timestamp ?: System.currentTimeMillis()
                if (ts <= since) return@watchSync
                synchronized(this) {
                    if (ts > newest) {
                        newest = ts
                        writeWatermark(slot.id, ts)
                    }
                }
                // Reading the room's tag is a store read: keep it off the SDK's callback thread.
                scope.launch {
                    val low = runCatching { push.isLowPriority(notification.roomId) }.getOrNull() == true
                    show(ChatKey(push.userId, notification.roomId), push.named(notification), lowPriority = low)
                }
            }
        }
    }

    /** A device asks to be verified. In front, the window shows that itself. */
    private fun askToVerify(slot: AccountSlot, accountId: String, request: VerificationStep.Incoming) {
        if (windowFocused && accounts.current.value === slot) return
        pendingAccount = slot.id
        pendingChat = null
        if (request.fromUserId == accountId) {
            showAppNotice("Verify your other device?", "\"${request.deviceName ?: request.deviceId}\" asks to be verified. Click to compare emojis.")
        } else {
            showAppNotice("${request.fromName ?: request.fromUserId} wants to verify with you", "Click to compare emojis.")
        }
    }

    /**
     * Called by the tray icon's action, which on Windows fires both for a
     * click on the pop-up and a double-click on the icon. Either way, the
     * chat that last notified is the one worth opening.
     */
    fun onTrayAction() {
        pendingAccount?.let(accounts::select)
        pendingAccount = null
        pendingChat?.let(::openChat)
        pendingChat = null
    }

    /** Opens a chat in the window, as if its notification was clicked. */
    fun openChat(chat: ChatKey) {
        opening?.cancel()
        opening = scope.launch { _openRequests.value = OpenChat(chat, profiles.reveal(chat)) }
    }

    private var opening: Job? = null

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

    private suspend fun show(chat: ChatKey, notification: PushNotification, lowPriority: Boolean) {
        val tray = tray ?: return
        // The chat is on screen: the message is already visible.
        if (windowFocused && chat in visibleChats) return
        // Windows plays its sound for every tray pop-up and can't be told not
        // to, so low-priority chats (silent on Android) stay unread in the list
        // without popping up.
        if (lowPriority && notification !is PushNotification.Invite) return
        synchronized(seen) {
            if (!seen.add(chat.accountId + notification.eventId)) return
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
        val profile = profiles.labelFor(chat)
        pendingAccount = null
        pendingChat = chat
        tray.sendNotification(Notification(if (profile == null) title else "$title · $profile", body, Notification.Type.None))
    }

    private fun watermarkFile(slotId: String) =
        File(dataDir, if (slotId == Accounts.FIRST) "notified-until" else "notified-until-$slotId")

    private fun readWatermark(slotId: String): Long =
        watermarks[slotId] ?: runCatching { watermarkFile(slotId).readText().trim().toLong() }.getOrDefault(0L)

    private fun writeWatermark(slotId: String, ts: Long) {
        watermarks[slotId] = ts
        runCatching { watermarkFile(slotId).writeText(ts.toString()) }
    }

    private companion object {
        /** Never pop up anything older than this, even after a long time closed. */
        const val LOOKBACK_MS = 6 * 60 * 60 * 1000L
    }
}
