package app.nectar.scheduling

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.nectar.NectarApplication
import app.nectar.core.matrix.scheduling.PermanentSendException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Sends one on-device scheduled message once the account's session is up. */
class ScheduledSendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.failure()
        // Starting the process restores the sessions in the background; wait for them.
        val accounts = (applicationContext as NectarApplication).accounts
        accounts.started()
        val signedIn = accounts.slots.value.filter { it.userId != null }
        if (signedIn.isEmpty()) return Result.success()
        val sessions = signedIn.map { slot -> withTimeoutOrNull(SESSION_TIMEOUT_MS) { slot.session.filterNotNull().first() } }
        val session = sessions.firstOrNull { s -> s != null && s.scheduler.messages.value.any { it.id == id } }
            // Nobody's message any more, unless it belongs to an account that hasn't started.
            ?: return if (null in sessions) Result.retry() else Result.success()

        return try {
            session.scheduler.sendDue(id)
            Result.success()
        } catch (e: PermanentSendException) {
            // Left on the Scheduled screen with the error, to send or cancel by hand.
            Result.failure()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep trying (backoff caps at 5 hours): a server outage shouldn't drop the message.
            Result.retry()
        }
    }

    /** Only used when expedited work runs as a foreground service (Android 11 and older). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Scheduled messages", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setContentTitle("Sending a scheduled message")
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_ID = "scheduled_message_id"
        private const val CHANNEL = "scheduled_send"
        private const val NOTIFICATION_ID = 4140
        private const val SESSION_TIMEOUT_MS = 60_000L
    }
}
