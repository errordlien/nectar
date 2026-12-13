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

    init {
        createChannels()
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    fun show(message: PushNotification.Message, ownUserId: String) {
        if (!manager.areNotificationsEnabled()) return
        val tag = messageTag(message.roomId)
        val existing = manager.activeNotifications.firstOrNull { it.tag == tag && it.id == ID }?.notification
        val shownIds = existing?.extras?.getStringArrayList(EXTRA_EVENT_IDS).orEmpty()
        // The same event can be pushed twice (retries, re-registration).
        if (message.eventId in shownIds) return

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

        fun messageTag(roomId: String) = MESSAGE_PREFIX + roomId
        fun inviteTag(roomId: String) = INVITE_PREFIX + roomId
    }
}
