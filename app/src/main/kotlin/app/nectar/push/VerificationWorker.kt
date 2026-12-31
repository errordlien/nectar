package app.nectar.push

import android.content.Context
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
 * Keeps Nectar running after a push that another device asks to be verified,
 * until the request is here. Work for the same reason as [PushFetchWorker].
 */
class VerificationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        (applicationContext as NectarApplication).verificationNotifier.awaitRequest(inputData.getString(KEY_SLOT_ID))
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = PushFetchWorker.foregroundInfo(applicationContext)

    companion object {
        private const val KEY_SLOT_ID = "slot_id"

        /** Starts over for each push, so the last one gets its full time. */
        fun enqueue(context: Context, slotId: String?) {
            val request = OneTimeWorkRequestBuilder<VerificationWorker>()
                .setInputData(workDataOf(KEY_SLOT_ID to slotId))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("verify:${slotId.orEmpty()}", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
