package app.nectar.scheduling

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.nectar.NectarApplication

/** Fires at the send time when exact alarms are allowed, and hands off to WorkManager. */
class ScheduledSendAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val id = intent.getStringExtra(ScheduledSendWorker.KEY_ID) ?: return
        (context.applicationContext as NectarApplication).deviceScheduler.runNow(id)
    }

    companion object {
        const val ACTION = "app.nectar.action.SEND_SCHEDULED"
    }
}
