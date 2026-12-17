package app.nectar.push

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import app.nectar.MainActivity
import app.nectar.core.matrix.push.PushNotification

/**
 * Chat notifications from push: one conversation-style notification per room
 * that collects the latest messages, like any messaging app.
 *
 * Notifications are keyed by tag (`msg:<roomId>`), so they never collide with
 * call redirect's numeric ids.
 */
class MessageNotifier(private val context: Context) {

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
    fun show(message: PushNotification.Message, ownUserId: String) {
        if (!manager.areNotificationsEnabled()) return
        val tag = messageTag(message.roomId)
        val existing = manager.activeNotifications.firstOrNull { it.tag == tag && it.id == ID }?.notification
        val shownIds = existing?.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        // The same event can be pushed twice (retries, re-registration), or come from push and sync.
        if (message.eventId in shownIds) return
        if (!firstTime(message.eventId)) return

        val me = Person.Builder().setName("You").setKey(ownUserId).build()
        val style = existing?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(me)
        style.setConversationTitle(if (message.isDirect) null else message.roomName)
        style.setGroupConversation(!message.isDirect)
        val sender = Person.Builder()
            .setName(message.senderName)
            .setKey(message.senderId)
            .build()
        style.addMessage(NotificationCompat.MessagingStyle.Message(message.body, message.timestampMillis, sender))
        while (style.messages.size > MAX_MESSAGES) style.messages.removeAt(0)

        val ids = ArrayList((shownIds + message.eventId).takeLast(MAX_MESSAGES))
        val noisy = message.isNoisy || message.mentionsMe
        val notification = NotificationCompat.Builder(context, if (noisy) CHANNEL_MESSAGES else CHANNEL_QUIET)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(message.timestampMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setSilent(!noisy)
            .setContentIntent(openRoom(message.roomId))
            .addPerson(sender)
            .addExtras(Bundle().apply { putStringArrayList(EXTRA_EVENT_IDS, ids) })
            .build()
        manager.notify(tag, ID, notification)
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showInvite(invite: PushNotification.Invite) {
        if (!manager.areNotificationsEnabled()) return
        if (!firstTime(invite.eventId)) return
        val text = if (invite.isDirect) {
            "${invite.inviterName} wants to chat"
        } else {
            "${invite.inviterName} invited you to ${invite.roomName}"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Invitation")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(openRoom(invite.roomId))
            .build()
        manager.notify(inviteTag(invite.roomId), ID, notification)
    }

    /**
     * Something new in [roomId] that couldn't be fetched or decrypted. Skipped
     * if the room already shows a real notification; a later real one replaces it.
     */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showFallback(roomId: String, eventId: String) {
        if (!manager.areNotificationsEnabled()) return
        val tag = messageTag(roomId)
        if (manager.activeNotifications.any { it.tag == tag && it.id == ID }) return
        // Not recorded as shown: the real message may still arrive by sync and should replace this.
        if (synchronized(this) { eventId in recent }) return
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New message")
            .setContentText("Open Nectar to read it")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openRoom(roomId))
            .build()
        manager.notify(tag, ID, notification)
    }

    /** The troubleshooter's test: proves the channel shows and sounds. */
    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun showTest(text: String): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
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

    private fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New messages in your chats, from every network."
            },
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_QUIET, "Quiet messages", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Messages your notification settings say not to make a sound for."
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
        const val MAX_MESSAGES = 8
        const val RECENT_MAX = 500
        const val TEST_TAG = "test"

        fun messageTag(roomId: String) = MESSAGE_PREFIX + roomId
        fun inviteTag(roomId: String) = INVITE_PREFIX + roomId
    }
}
