package app.nectar.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.nectar.NectarApplication
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.prefs.AppPrefs
import kotlin.coroutines.cancellation.CancellationException

/**
 * Sends a notification reply, or marks a chat read, for [MessageActionReceiver].
 *
 * A reply is added to the chat's notification as your own message once sent
 * (that's how Android and Android Auto know it went), and the chat is marked
 * read, as replying means you've seen it. The notification itself stays, per
 * the rule that only a swipe, a tap or opening the chat removes it.
 * Mark-as-read is the user saying they've seen it, so that one does clear it.
 */
class MessageActionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as NectarApplication
        val roomId = inputData.getString(KEY_ROOM_ID) ?: return Result.failure()
        val chat = ChatKey(inputData.getString(KEY_ACCOUNT_ID).orEmpty(), roomId)
        val action = inputData.getString(KEY_ACTION) ?: return Result.failure()
        val text = inputData.getString(KEY_TEXT)
        val notifier = app.messageNotifier

        // Starting the process restores the session in the background; wait for it.
        val account = chat.accountId.ifEmpty { app.accounts.whoHas(roomId)?.userId }
        val session = account?.let { app.accounts.awaitSession(it, SESSION_TIMEOUT_MS) }
        if (session == null) {
            if (action == REPLY) notifier.showReplyFailed(chat)
            return Result.failure()
        }

        val publicReceipts = AppPrefs.get(applicationContext).state.value.sendReadReceipts
        return try {
            session.openConversation(roomId).use { conversation ->
                if (action == REPLY && text != null) {
                    conversation.sendText(text)
                    notifier.showOwnReply(chat, text)
                }
                conversation.markAsRead(public = publicReceipts)
            }
            if (action == MARK_READ) notifier.clearRoom(chat)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not retried: a reply sent minutes late, after the driver has moved on, is worse than a clear failure.
            if (action == REPLY) notifier.showReplyFailed(chat)
            Result.failure()
        }
    }

    /** Only used when expedited work runs as a foreground service (Android 11 and older). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Sending replies", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setContentTitle("Sending your reply")
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_ACTION = "action"
        const val KEY_ROOM_ID = "room_id"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_TEXT = "text"
        const val REPLY = "reply"
        const val MARK_READ = "mark_read"
        private const val CHANNEL = "message_actions"
        private const val NOTIFICATION_ID = 4141
        private const val SESSION_TIMEOUT_MS = 30_000L
    }
}
