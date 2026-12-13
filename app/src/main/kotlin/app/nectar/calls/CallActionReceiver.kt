package app.nectar.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.nectar.NectarApplication

/** Handles notification buttons that don't open a screen (Dismiss). */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val call = CallExtras.get(intent) ?: return
        when (intent.action) {
            ACTION_DISMISS -> (context.applicationContext as NectarApplication).callNotifier.handled(call.roomId)
        }
    }

    companion object {
        const val ACTION_DISMISS = "app.nectar.calls.DISMISS"
    }
}
