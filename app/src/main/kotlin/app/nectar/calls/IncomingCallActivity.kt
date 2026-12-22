package app.nectar.calls

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.nectar.ui.components.isShortWindow
import app.nectar.ui.components.readableWidth
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.nectar.MainActivity
import app.nectar.NectarApplication
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.ui.NectarTheme
import kotlinx.coroutines.launch

/**
 * The full-screen incoming (or missed) call screen. Every option here is a
 * [RedirectTarget]: take a Matrix call here or a bridged one in the network's own app, call back by
 * phone, open the chat, or brush it off with a quick reply over the bridge.
 */
class IncomingCallActivity : ComponentActivity() {

    private val app get() = application as NectarApplication
    private var call by mutableStateOf<CallSignal?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        enableEdgeToEdge()
        setContent {
            NectarTheme {
                call?.let { c ->
                    val targets = remember(c) { app.callRedirector.targetsFor(this, c) }
                    CallScreen(c, targets, ::perform, ::dismiss)
                }
            }
        }
        handle(intent, fresh = savedInstanceState == null)
        // Follow the call: if it stops ringing while this screen is up, switch to
        // missed-call mode; if it was dealt with elsewhere, get out of the way.
        lifecycleScope.launch {
            app.callNotifier.outcomes.collect { outcomes ->
                val c = call ?: return@collect
                if (c.phase != CallPhase.Ringing) return@collect
                when (outcomes[c.eventId]) {
                    CallOutcome.Missed -> call = c.copy(phase = CallPhase.Missed)
                    CallOutcome.Handled -> finish()
                    CallOutcome.Ringing, null -> Unit
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent, fresh = true)
    }

    private fun handle(intent: Intent, fresh: Boolean) {
        var incoming = CallExtras.get(intent) ?: return finish()
        // From a previous sign-in (old notification after logout or an account switch).
        val session = app.sessionController.session.value
        if (session != null && session.userId != incoming.accountId) return finish()
        // Process restarted mid-ring: nothing is ringing any more, so treat it as missed.
        if (incoming.phase == CallPhase.Ringing &&
            System.currentTimeMillis() - incoming.timestampMillis > CallNotifier.RING_TIMEOUT_MS
        ) {
            incoming = incoming.copy(phase = CallPhase.Missed)
        }
        call = incoming
        // The notification's answer button goes straight to the best option.
        if (fresh && intent.action == ACTION_ANSWER && incoming.phase == CallPhase.Ringing) {
            app.callRedirector.targetsFor(this, incoming).firstOrNull()?.let(::perform)
        }
    }

    private fun perform(target: RedirectTarget) {
        val c = call ?: return
        when (target) {
            is RedirectTarget.MatrixCall -> {
                startActivity(target.intent(this))
                done(c)
            }
            is RedirectTarget.External -> afterUnlock {
                try {
                    startActivity(target.intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "That app isn't installed.", Toast.LENGTH_SHORT).show()
                    return@afterUnlock
                }
                done(c)
            }
            is RedirectTarget.OpenChat -> afterUnlock {
                app.requestOpenRoom(target.roomId)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                done(c)
            }
            is RedirectTarget.QuickReply -> {
                val session = app.sessionController.session.value?.takeIf { it.userId == c.accountId }
                if (session == null) {
                    Toast.makeText(this, "Nectar isn't connected yet.", Toast.LENGTH_SHORT).show()
                    return
                }
                // App scope: the send must outlive this screen.
                app.appScope.launch {
                    val sent = runCatching { session.openConversation(target.roomId).use { it.sendText(target.text) } }.isSuccess
                    Toast.makeText(app, if (sent) "Reply sent" else "Couldn't send the reply", Toast.LENGTH_SHORT).show()
                }
                done(c)
            }
        }
    }

    private fun dismiss() {
        call?.let {
            app.callNotifier.handled(it.roomId)
            if (it.canDecline) app.matrixCalls.decline(it)
        }
        finish()
    }

    private fun done(c: CallSignal) {
        app.callNotifier.handled(c.roomId)
        app.callNotifier.clearMissed(c.roomId)
        finish()
    }

    /** Other apps can't open over the lock screen, so unlock first. */
    private fun afterUnlock(action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return action()
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    lifecycleScope.launch { action() }
                }
            },
        )
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    companion object {
        const val ACTION_SHOW = "app.nectar.calls.SHOW"
        const val ACTION_ANSWER = "app.nectar.calls.ANSWER"
    }
}

@Composable
private fun CallScreen(
    call: CallSignal,
    targets: List<RedirectTarget>,
    onPick: (RedirectTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        // Scrolls when it doesn't fit (landscape, large font size); otherwise the
        // buttons sit at the bottom, within thumb reach.
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val minHeight = maxHeight
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = minHeight)
                    .readableWidth(480.dp)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(if (isShortWindow()) 8.dp else 48.dp))
                Text(headline(call), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(call.callerName, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
                if (!call.isDirect) {
                    Text("in ${call.roomName}", style = MaterialTheme.typography.bodyLarge)
                }
                if (call.network != CallNetwork.Matrix && call.phase == CallPhase.Ringing) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Bridges can't carry ${call.network.displayName} calls, so pick up in the app instead.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.weight(1f))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    targets.forEachIndexed { index, target ->
                        val label = if (call.phase != CallPhase.Ringing) target.label.replace("Answer in", "Call back in") else target.label
                        if (index == 0) {
                            Button(onClick = { onPick(target) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                        } else {
                            OutlinedButton(onClick = { onPick(target) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                        }
                    }
                    TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                        Text(if (call.canDecline) "Decline" else if (call.phase == CallPhase.Ringing) "Dismiss" else "Close")
                    }
                }
            }
        }
    }
}

private fun headline(call: CallSignal): String {
    val kind = if (call.isVideo) "video call" else "call"
    val network = if (call.network == CallNetwork.Unknown) "" else "${call.network.displayName} "
    return when (call.phase) {
        CallPhase.Ringing -> "Incoming $network$kind"
        CallPhase.Ended, CallPhase.HandledElsewhere, CallPhase.Missed -> "Missed $network$kind"
    }
}
