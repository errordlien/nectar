package app.nectar.calls

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.nectar.NectarApplication
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal

/**
 * What a tap on a call notification opens. Draws nothing: it hands straight
 * off to the network's own app (WhatsApp, Signal, Messenger...), or to
 * Nectar's own call screen for Matrix, to answer a ringing call or to call
 * back after a missed one, and stops the ring.
 *
 * It's an activity rather than a direct PendingIntent to the other app so it
 * can stop the ringing, clear the missed call, unlock the phone first, and
 * fall back to the call screen's options when the app isn't installed. Android
 * 12+ doesn't let a broadcast receiver do any of that from a notification tap.
 */
class CallHandoffActivity : ComponentActivity() {

    private val app get() = application as NectarApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return finish()
        var call = CallExtras.get(intent) ?: return finish()
        // From a previous sign-in (old notification after logout or an account switch).
        val session = app.sessionController.session.value
        if (session != null && session.userId != call.accountId) return finish()
        // Process restarted mid-ring: the call has stopped ringing, so call back instead.
        if (call.phase == CallPhase.Ringing &&
            System.currentTimeMillis() - call.timestampMillis > CallNotifier.RING_TIMEOUT_MS
        ) {
            call = call.copy(phase = CallPhase.Missed)
        }
        val target = when (val first = app.callRedirector.targetsFor(this, call).firstOrNull()) {
            is RedirectTarget.MatrixCall -> {
                // Our own screen shows over the lock screen; no need to unlock.
                startActivity(first.intent(this))
                return done(call)
            }
            is RedirectTarget.External -> first.intent
            else -> return showOptions(call)
        }
        afterUnlock(onCancelled = ::finish) {
            try {
                startActivity(target)
            } catch (_: ActivityNotFoundException) {
                return@afterUnlock showOptions(call)
            } catch (_: SecurityException) {
                return@afterUnlock showOptions(call)
            }
            done(call)
        }
    }

    private fun done(call: CallSignal) {
        app.callNotifier.handled(call.roomId)
        app.callNotifier.clearMissed(call.roomId)
        finish()
    }

    /** No app to hand off to: show the call screen with the other options. */
    private fun showOptions(call: CallSignal) {
        startActivity(
            CallExtras.put(
                Intent(this, IncomingCallActivity::class.java)
                    .setAction(IncomingCallActivity.ACTION_SHOW)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                call,
            ),
        )
        finish()
    }

    /** Other apps can't open over the lock screen, so unlock first. */
    private fun afterUnlock(onCancelled: () -> Unit, action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return action()
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = action()
                override fun onDismissCancelled() = onCancelled()
                override fun onDismissError() = onCancelled()
            },
        )
    }
}
