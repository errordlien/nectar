package app.nectar.scheduling

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.nectar.core.matrix.scheduling.DeviceScheduler
import java.util.concurrent.TimeUnit

/**
 * On-device fallback for send-later.
 *
 * Every message gets a delayed WorkManager job, which survives reboots but can
 * run late while the phone dozes. When the user has allowed exact alarms we
 * also set one for the send time; it fires through Doze and pulls the job
 * forward as expedited work.
 */
class WorkDeviceScheduler(private val context: Context) : DeviceScheduler {

    private val workManager get() = WorkManager.getInstance(context)
    private val alarms get() = context.getSystemService(AlarmManager::class.java)

    override fun enqueue(id: String, sendAtMillis: Long) {
        // A new time retires any alarm-triggered run queued for the old one.
        workManager.cancelUniqueWork(nowWorkName(id))
        schedule(id, sendAtMillis, ExistingWorkPolicy.REPLACE)
    }

    override fun ensure(id: String, sendAtMillis: Long) = schedule(id, sendAtMillis, ExistingWorkPolicy.KEEP)

    override fun cancel(id: String) {
        workManager.cancelUniqueWork(workName(id))
        workManager.cancelUniqueWork(nowWorkName(id))
        alarms.cancel(alarmIntent(id))
    }

    /**
     * Called from the alarm: run now, expedited so Doze doesn't hold it back.
     * Uses its own work name so it never cancels the backup job mid-send;
     * [app.nectar.core.matrix.scheduling.MessageScheduler.sendDue] makes sure
     * only one of them actually sends.
     */
    fun runNow(id: String) {
        workManager.enqueueUniqueWork(
            nowWorkName(id),
            ExistingWorkPolicy.KEEP,
            request(id).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
        )
    }

    private fun schedule(id: String, sendAtMillis: Long, policy: ExistingWorkPolicy) {
        val delay = (sendAtMillis - System.currentTimeMillis()).coerceAtLeast(0)
        workManager.enqueueUniqueWork(
            workName(id),
            policy,
            request(id).setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
        )
        // A past-due alarm would fire straight away; the job above already covers that case.
        if (sendAtMillis > System.currentTimeMillis() && canUseExactAlarms(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, sendAtMillis, alarmIntent(id))
        }
    }

    private fun request(id: String) = OneTimeWorkRequestBuilder<ScheduledSendWorker>()
        .setInputData(workDataOf(ScheduledSendWorker.KEY_ID to id))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .addTag(TAG)

    private fun alarmIntent(id: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        id.hashCode(),
        Intent(context, ScheduledSendAlarmReceiver::class.java)
            .setAction(ScheduledSendAlarmReceiver.ACTION)
            .putExtra(ScheduledSendWorker.KEY_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val TAG = "scheduled-send"
        private fun workName(id: String) = "scheduled-send-$id"
        private fun nowWorkName(id: String) = "scheduled-send-now-$id"

        /** Exact alarms need the user's say-so from Android 12 (and are off by default from 14). */
        fun canUseExactAlarms(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }
}
