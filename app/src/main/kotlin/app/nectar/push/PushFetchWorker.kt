package app.nectar.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.nectar.NectarApplication

/**
 * Turns one push into a notification: waits for the session (a push often
 * starts the app from cold), fetches and decrypts the event, and shows it.
 *
 * This runs as expedited work rather than a coroutine launched from the push
 * service, because the push service returns at once: Android then treats the
 * closed app's process as cached, and freezes or kills it (Android 12+ freezes
 * cached apps within seconds), so the fetch never finished and nothing showed.
 * A running job keeps the process alive and unfrozen until the notification
 * is up. High-priority FCM messages let the app start expedited work even
 * from the background.
 */
class PushFetchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val roomId = inputData.getString(KEY_ROOM_ID) ?: return Result.failure()
        val eventId = inputData.getString(KEY_EVENT_ID) ?: return Result.failure()
        (applicationContext as NectarApplication).pushManager.fetchAndShow(inputData.getString(KEY_SLOT_ID), roomId, eventId)
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    companion object {
        private const val KEY_ROOM_ID = "room_id"
        private const val KEY_EVENT_ID = "event_id"
        private const val KEY_SLOT_ID = "slot_id"
        private const val CHANNEL = "push_fetch"
        private const val NOTIFICATION_ID = 4242

        /** Only used when expedited work runs as a foreground service (Android 11 and older). */
        fun foregroundInfo(context: Context): ForegroundInfo {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Checking for new messages", NotificationManager.IMPORTANCE_MIN),
                )
            }
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Checking for new messages")
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .build()
            return ForegroundInfo(NOTIFICATION_ID, notification)
        }

        /** Queues the fetch of one pushed event for one account. A repeat push for the same event is ignored. */
        fun enqueue(context: Context, slotId: String?, roomId: String, eventId: String) {
            val request = OneTimeWorkRequestBuilder<PushFetchWorker>()
                .setInputData(workDataOf(KEY_SLOT_ID to slotId, KEY_ROOM_ID to roomId, KEY_EVENT_ID to eventId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("push:${slotId.orEmpty()}:$eventId", ExistingWorkPolicy.KEEP, request)
        }
    }
}
