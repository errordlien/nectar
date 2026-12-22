package app.nectar.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.nectar.NectarApplication
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal

/** Handles notification buttons that don't open a screen (Dismiss, or Decline for a Matrix call). */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val call = CallExtras.get(intent) ?: return
        if (intent.action != ACTION_DISMISS) return
        val app = context.applicationContext as NectarApplication
        app.callNotifier.handled(call.roomId)
        if (call.canDecline) {
            // Telling the caller takes a moment, and Nectar may only be awake for this.
            val pending = goAsync()
            app.matrixCalls.decline(call).invokeOnCompletion { pending.finish() }
        }
    }

    companion object {
        const val ACTION_DISMISS = "app.nectar.calls.DISMISS"
    }
}

/** Only Matrix has a way to turn a call down; a bridged one just stops ringing here. */
internal val CallSignal.canDecline: Boolean
    get() = network == CallNetwork.Matrix && phase == CallPhase.Ringing
