package app.nectar.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.nectar.core.matrix.accounts.ChatKey

/**
 * Reply and mark-as-read from a message notification: inline in the phone's
 * notification shade, or by voice in Android Auto. No screen opens; the work
 * runs in [MessageActionWorker], which waits for the session if the app was
 * closed.
 */
class MessageActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val roomId = intent.getStringExtra(EXTRA_ROOM_ID) ?: return
        val accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID).orEmpty()
        val data = when (intent.action) {
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_REPLY_TEXT)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (text.isEmpty()) return
                workDataOf(
                    MessageActionWorker.KEY_ACTION to MessageActionWorker.REPLY,
                    MessageActionWorker.KEY_ROOM_ID to roomId,
                    MessageActionWorker.KEY_ACCOUNT_ID to accountId,
                    MessageActionWorker.KEY_TEXT to text,
                )
            }
            ACTION_MARK_READ -> workDataOf(
                MessageActionWorker.KEY_ACTION to MessageActionWorker.MARK_READ,
                MessageActionWorker.KEY_ROOM_ID to roomId,
                MessageActionWorker.KEY_ACCOUNT_ID to accountId,
            )
            else -> return
        }
        val request = OneTimeWorkRequestBuilder<MessageActionWorker>()
            .setInputData(data)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        // Replies each get their own job (two quick replies are two messages); mark-as-read collapses.
        if (intent.action == ACTION_MARK_READ) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork("mark-read:${ChatKey(accountId, roomId).tag}", ExistingWorkPolicy.REPLACE, request)
        } else {
            WorkManager.getInstance(context).enqueue(request)
        }
    }

    companion object {
        const val ACTION_REPLY = "app.nectar.action.REPLY"
        const val ACTION_MARK_READ = "app.nectar.action.MARK_READ"
        const val EXTRA_ROOM_ID = "app.nectar.extra.ROOM_ID"
        const val EXTRA_ACCOUNT_ID = "app.nectar.extra.ACCOUNT_ID"
        const val KEY_REPLY_TEXT = "app.nectar.REPLY_TEXT"
    }
}
