package app.nectar.push

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import app.nectar.MainActivity
import app.nectar.core.matrix.push.PushNotification

/**
 * Chat notifications from push: one conversation-style notification per room
 * that collects the latest messages, like any messaging app.
 *
 * Notifications are keyed by tag (`msg:<roomId>`), so they never collide with
 * call redirect's numeric ids.
 *
 * A notification stays until the user swipes it away, taps it, or opens that
 * chat in Nectar ([clearRoom]). New messages are added to it, never replace
 * it, and nothing else (read receipts from other devices, sync, push) clears it.
 *
 * Chats marked low priority always go to the quiet channel (Android's
 * "Silent" section: no sound, no pop-up), mentions included, and move an
 * existing loud notification there too. They still stay until dismissed.
 *
 * Each one carries a Reply action (inline in the shade, by voice in Android
 * Auto) and an invisible Mark-as-read action that only Android Auto shows.
 * Both are what Android Auto needs to read the chat aloud in the car.
 *
 * With [hideContent] on, a room's notification is only a count of new messages,
 * without the actions: nobody should answer a message they can't see.
 */
class MessageNotifier(
    private val context: Context,
    /** The app lock's option to leave out who wrote and what (see [hideShown]). */
    private val hideContent: () -> Boolean,
) {

    private val manager = NotificationManagerCompat.from(context)

    /**
     * Events notified recently, oldest first. Push and sync can both report the
     * same event; this drops the second even if the first was swiped away.
     */
    private val recent = LinkedHashSet<String>()

    @Synchronized
    private fun firstTime(eventId: String): Boolean {
        if (!recent.add(eventId)) return false
        while (recent.size > RECENT_MAX) recent.remove(recent.first())
        return true
    }

    /** Whether Android will actually show a message notification right now. */
    fun canShow(): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(CHANNEL_MESSAGES) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    init {
        createChannels()
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun show(message: PushNotification.Message, ownUserId: String, lowPriority: Boolean = false) {
        if (!manager.areNotificationsEnabled()) return
        val existing = activeRoomNotification(message.roomId)
        val shownIds = existing?.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        // The same event can be pushed twice (retries, re-registration), or come from push and sync.
        if (message.eventId in shownIds) return
        if (!firstTime(message.eventId)) return

        val sender = Person.Builder()
            .setName(message.senderName)
            .setKey(message.senderId)
            .build()
        val style = roomStyle(existing, ownUserId)
        style.setConversationTitle(if (message.isDirect) null else message.roomName)
        style.setGroupConversation(!message.isDirect)
        // This message may have been shown as a "couldn't load" placeholder; the real one takes its place.
        style.messages.removeAll { it.extras.getString(EXTRA_PLACEHOLDER_FOR) == message.eventId }
        style.addMessage(NotificationCompat.MessagingStyle.Message(message.body, message.timestampMillis, sender))
        post(
            roomId = message.roomId,
            existing = existing,
            style = style,
            eventIds = shownIds + message.eventId,
            noisy = message.isNoisy || message.mentionsMe,
            whenMillis = message.timestampMillis,
            person = sender,
            lowPriority = lowPriority,
        )
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showInvite(invite: PushNotification.Invite) {
        if (!manager.areNotificationsEnabled()) return
        if (!firstTime(invite.eventId)) return
        val text = if (hideContent()) {
            HIDDEN_INVITE
        } else if (invite.isDirect) {
            "${invite.inviterName} wants to chat"
        } else {
            "${invite.inviterName} invited you to ${invite.roomName}"
        }
        postInvite(invite.roomId, text, silent = false)
    }

    @SuppressLint("MissingPermission") // Callers check areNotificationsEnabled().
    private fun postInvite(roomId: String, text: String, silent: Boolean) {
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(app.nectar.R.drawable.ic_stat_nectar)
            .setContentTitle("Invitation")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setSilent(silent)
            .setContentIntent(openRoom(roomId))
            .build()
        manager.notify(inviteTag(roomId), ID, notification)
    }

    /**
     * Something new in [roomId] that couldn't be fetched or decrypted. It's
     * added to the room's notification as a placeholder, never replacing what's
     * there; if the real message arrives later (e.g. by sync), it takes the
     * placeholder's place.
     */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showFallback(roomId: String, eventId: String, lowPriority: Boolean = false) {
        if (!manager.areNotificationsEnabled()) return
        // Not recorded as shown: the real message may still arrive by sync and should replace this.
        if (synchronized(this) { eventId in recent }) return
        val existing = activeRoomNotification(roomId)
        val shownIds = existing?.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        val style = roomStyle(existing, ownUserId = "")
        if (eventId in shownIds || style.messages.any { it.extras.getString(EXTRA_PLACEHOLDER_FOR) == eventId }) return
        val now = System.currentTimeMillis()
        val placeholder = NotificationCompat.MessagingStyle.Message("Open Nectar to read it", now, PLACEHOLDER_SENDER)
        placeholder.extras.putString(EXTRA_PLACEHOLDER_FOR, eventId)
        style.addMessage(placeholder)
        post(roomId, existing, style, shownIds, noisy = true, whenMillis = now, person = null, lowPriority = lowPriority, unrecorded = 1)
    }

    /**
     * [eventId] gets a notification of another kind. Drops its placeholder, if
     * it couldn't be loaded at first, and doesn't make one later.
     */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun shownElsewhere(roomId: String, eventId: String) {
        firstTime(eventId)
        if (!manager.areNotificationsEnabled()) return
        val existing = activeRoomNotification(roomId) ?: return
        val style = roomStyle(existing, ownUserId = "")
        if (!style.messages.removeAll { it.extras.getString(EXTRA_PLACEHOLDER_FOR) == eventId }) return
        if (style.messages.isEmpty()) {
            manager.cancel(messageTag(roomId), ID)
            return
        }
        val shownIds = existing.extras.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        post(roomId, existing, style, shownIds, noisy = false, whenMillis = existing.`when`, person = null)
    }

    /**
     * A reply sent from the notification (shade or Android Auto): added to the
     * conversation as your own message, which also tells Android the reply went
     * through. Quiet, and never a new notification if it was swiped away.
     */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showOwnReply(roomId: String, text: String, ownUserId: String) {
        if (!manager.areNotificationsEnabled()) return
        val existing = activeRoomNotification(roomId) ?: return
        val shownIds = existing.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        val style = roomStyle(existing, ownUserId)
        val now = System.currentTimeMillis()
        // A null sender is the device user (MessagingStyle's "me").
        style.addMessage(NotificationCompat.MessagingStyle.Message(text, now, null as Person?))
        post(roomId, existing, style, shownIds, noisy = false, whenMillis = now, person = null)
    }

    /** A notification reply couldn't be sent: say so in the conversation, so it isn't silently lost. */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showReplyFailed(roomId: String) {
        if (!manager.areNotificationsEnabled()) return
        val existing = activeRoomNotification(roomId)
        val shownIds = existing?.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        val style = roomStyle(existing, ownUserId = "")
        val now = System.currentTimeMillis()
        style.addMessage(NotificationCompat.MessagingStyle.Message("Your reply wasn't sent. Open Nectar to try again.", now, NECTAR_SENDER))
        post(roomId, existing, style, shownIds, noisy = true, whenMillis = now, person = null)
    }

    /** Takes names and text out of the notifications already in the shade, without a sound. They stay until dismissed. */
    fun hideShown() {
        if (!manager.areNotificationsEnabled()) return
        for (shown in manager.activeNotifications) {
            val tag = shown.tag ?: continue
            val notification = shown.notification
            if (tag.startsWith(INVITE_PREFIX)) {
                val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                if (text != HIDDEN_INVITE) postInvite(tag.removePrefix(INVITE_PREFIX), HIDDEN_INVITE, silent = true)
            } else if (tag.startsWith(MESSAGE_PREFIX) && !notification.extras.getBoolean(EXTRA_HIDDEN)) {
                post(
                    roomId = tag.removePrefix(MESSAGE_PREFIX),
                    existing = notification,
                    style = roomStyle(notification, ownUserId = ""),
                    eventIds = notification.extras.getStringArrayList(EXTRA_EVENT_IDS).orEmpty(),
                    noisy = false,
                    whenMillis = notification.`when`,
                    person = null,
                )
            }
        }
    }

    /** All a hidden notification says. */
    private fun hiddenStyle(count: Int): NotificationCompat.MessagingStyle {
        val text = if (count > 1) "$count new messages" else "New message"
        return NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
            .addMessage(NotificationCompat.MessagingStyle.Message(text, System.currentTimeMillis(), NECTAR_SENDER))
    }

    private fun activeRoomNotification(roomId: String): Notification? {
        val tag = messageTag(roomId)
        return manager.activeNotifications.firstOrNull { it.tag == tag && it.id == ID }?.notification
    }

    /** The room's notification so far, so new messages are added to it rather than replacing it. */
    private fun roomStyle(existing: Notification?, ownUserId: String): NotificationCompat.MessagingStyle {
        existing?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }?.let { return it }
        val me = Person.Builder().setName("You").apply { if (ownUserId.isNotEmpty()) setKey(ownUserId) }.build()
        val style = NotificationCompat.MessagingStyle(me)
        // An older single-line notification (from before this version): keep what it said.
        val oldText = existing?.extras?.getCharSequence(Notification.EXTRA_TEXT)
        if (existing != null && oldText != null) {
            val oldTitle = existing.extras.getCharSequence(Notification.EXTRA_TITLE) ?: "New message"
            val oldSender = Person.Builder().setName(oldTitle).build()
            style.addMessage(NotificationCompat.MessagingStyle.Message(oldText, existing.`when`, oldSender))
        }
        return style
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    private fun post(
        roomId: String,
        existing: Notification?,
        style: NotificationCompat.MessagingStyle,
        eventIds: List<String>,
        noisy: Boolean,
        whenMillis: Long,
        person: Person?,
        lowPriority: Boolean = false,
        /** New messages that aren't in [eventIds], for the count when content is hidden. */
        unrecorded: Int = 0,
    ) {
        val hidden = hideContent()
        // Android keeps at most this many; older ones roll off only past it.
        while (style.messages.size > MAX_MESSAGES) style.messages.removeAt(0)
        // A quiet message never moves a loud notification to the silent section,
        // except in a low-priority chat, which always lives there.
        val channel = when {
            lowPriority -> CHANNEL_QUIET
            noisy || existing?.channelId == CHANNEL_MESSAGES -> CHANNEL_MESSAGES
            else -> CHANNEL_QUIET
        }
        val silent = lowPriority || !noisy
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(app.nectar.R.drawable.ic_stat_nectar)
            .setStyle(if (hidden) hiddenStyle(eventIds.size + unrecorded) else style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(whenMillis)
            .setShowWhen(true)
            // Tapping it opens the chat, which counts as seen. Nothing else removes it.
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(false)
            .setSilent(silent)
            .setContentIntent(openRoom(roomId))
            .apply {
                if (!hidden) {
                    addAction(replyAction(roomId))
                    addInvisibleAction(markReadAction(roomId))
                    person?.let(::addPerson)
                }
            }
            .addExtras(
                Bundle().apply {
                    putStringArrayList(EXTRA_EVENT_IDS, ArrayList(eventIds.takeLast(MAX_IDS)))
                    putBoolean(EXTRA_HIDDEN, hidden)
                },
            )
            .build()
        manager.notify(messageTag(roomId), ID, notification)
    }

    /** The troubleshooter's test: proves the channel shows and sounds. */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showTest(text: String): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(app.nectar.R.drawable.ic_stat_nectar)
            .setContentTitle("Nectar test notification")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        manager.notify(TEST_TAG, ID, notification)
        return true
    }

    /** The room was opened: its notifications have been seen. */
    fun clearRoom(roomId: String) {
        manager.cancel(messageTag(roomId), ID)
        manager.cancel(inviteTag(roomId), ID)
    }

    fun clearAll() {
        manager.activeNotifications
            .filter { it.tag?.startsWith(MESSAGE_PREFIX) == true || it.tag?.startsWith(INVITE_PREFIX) == true }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    private fun openRoom(roomId: String): PendingIntent = PendingIntent.getActivity(
        context,
        roomId.hashCode(),
        Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_ROOM)
            .putExtra(MainActivity.EXTRA_ROOM_ID, roomId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Reply without opening the app. Android Auto requires exactly this shape: one RemoteInput, no UI, mutable intent. */
    private fun replyAction(roomId: String): NotificationCompat.Action {
        val intent = Intent(context, MessageActionReceiver::class.java)
            .setAction(MessageActionReceiver.ACTION_REPLY)
            .putExtra(MessageActionReceiver.EXTRA_ROOM_ID, roomId)
        // Mutable so Android (and Android Auto) can fill in the typed or spoken reply.
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode(roomId, REQUEST_REPLY),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val input = RemoteInput.Builder(MessageActionReceiver.KEY_REPLY_TEXT).setLabel("Reply").build()
        return NotificationCompat.Action.Builder(android.R.drawable.ic_menu_send, "Reply", pending)
            .addRemoteInput(input)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(true)
            // From the lock screen, only after unlocking (Android 12 and later).
            .setAuthenticationRequired(true)
            .build()
    }

    /** Shown only by Android Auto (invisible on the phone): marks the chat read and clears this notification. */
    private fun markReadAction(roomId: String): NotificationCompat.Action {
        val intent = Intent(context, MessageActionReceiver::class.java)
            .setAction(MessageActionReceiver.ACTION_MARK_READ)
            .putExtra(MessageActionReceiver.EXTRA_ROOM_ID, roomId)
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode(roomId, REQUEST_MARK_READ),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(android.R.drawable.ic_menu_view, "Mark as read", pending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    private fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New messages in your chats, from every network."
            },
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_QUIET, "Quiet messages", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Low-priority chats, and messages your notification settings say not to make a sound for."
            },
        )
    }

    private companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_QUIET = "messages_quiet"
        const val ID = 1
        const val MESSAGE_PREFIX = "msg:"
        const val INVITE_PREFIX = "invite:"
        const val EXTRA_EVENT_IDS = "app.nectar.EVENT_IDS"
        const val EXTRA_HIDDEN = "app.nectar.HIDDEN"
        const val HIDDEN_INVITE = "Someone invited you to a chat"
        const val EXTRA_PLACEHOLDER_FOR = "app.nectar.PLACEHOLDER_FOR"

        /** Android's own cap on messages kept in one conversation notification. */
        const val MAX_MESSAGES = 25
        const val MAX_IDS = 100
        const val RECENT_MAX = 500
        const val TEST_TAG = "test"
        const val REQUEST_REPLY = 1
        const val REQUEST_MARK_READ = 2

        /** Stable per room and action, so each chat's actions keep their own PendingIntent. */
        fun requestCode(roomId: String, action: Int) = roomId.hashCode() * 31 + action

        val NECTAR_SENDER: Person = Person.Builder()
            .setName("Nectar")
            .setKey("app.nectar.system")
            .build()

        val PLACEHOLDER_SENDER: Person = Person.Builder()
            .setName("New message")
            .setKey("app.nectar.placeholder")
            .build()

        fun messageTag(roomId: String) = MESSAGE_PREFIX + roomId
        fun inviteTag(roomId: String) = INVITE_PREFIX + roomId
    }
}
