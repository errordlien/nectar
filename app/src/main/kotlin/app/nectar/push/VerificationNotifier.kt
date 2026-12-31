package app.nectar.push

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.nectar.MainActivity
import app.nectar.R
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.security.DeviceTrust
import app.nectar.core.matrix.security.VerificationStep
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Notifies when another device asks to be verified while Nectar isn't on
 * screen. The homeserver doesn't push for those, so the device that asks
 * does (PhoneWaker), and [VerificationWorker] then waits here for the request.
 */
class VerificationNotifier(
    private val context: Context,
    private val accounts: Accounts,
    /** Whether Nectar is on screen, where the request shows by itself. */
    private val inFront: StateFlow<Boolean>,
) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Verification requests", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When a device you've just signed in on asks to be verified."
            },
        )
    }

    /** Runs for as long as Nectar does. */
    suspend fun watch() = accounts.forEach { slot ->
        slot.session.collectLatest { session ->
            if (session == null) return@collectLatest clear(slot)
            combine(session.security.verification.step, inFront, accounts.current) { step, front, current ->
                (step as? VerificationStep.Incoming).takeUnless { front && current === slot }
            }.distinctUntilChanged().collect { if (it == null) clear(slot) else show(slot, session.userId, it) }
        }
    }

    /**
     * A device pushed that it asks one of [slotId]'s account to verify it.
     * Gets the request from the server, and stays a while once it's here,
     * because Android may close Nectar after this and the request with it.
     */
    suspend fun awaitRequest(slotId: String?) {
        val slot = accounts.slot(slotId ?: Accounts.FIRST) ?: return
        val wasRunning = slot.controller.push.value != null
        val push = slot.controller.awaitPush(START_WAIT_MS) ?: return
        val session = withTimeoutOrNull(START_WAIT_MS) { slot.session.filterNotNull().first() } ?: return
        // A device that isn't verified can't vouch for another.
        if (session.security.state.value.device == DeviceTrust.Unverified) return
        val step = session.security.verification.step
        val busy = when (step.value) {
            VerificationStep.Idle, VerificationStep.Done, VerificationStep.Failed, is VerificationStep.Cancelled -> false
            else -> true
        }
        if (wasRunning && !inFront.value && !busy) {
            withTimeoutOrNull(RECONNECT_WAIT_MS) { runCatching { push.reconnect() } }
        }
        withTimeoutOrNull(REQUEST_WAIT_MS) { step.first { it is VerificationStep.Incoming } } ?: return
        withTimeoutOrNull(ANSWER_WAIT_MS) {
            combine(step, inFront) { now, front -> front || now !is VerificationStep.Incoming }.first { it }
        }
    }

    @SuppressLint("MissingPermission") // Checked by areNotificationsEnabled().
    private fun show(slot: AccountSlot, accountId: String, request: VerificationStep.Incoming) {
        if (!manager.areNotificationsEnabled()) return
        val own = request.fromUserId == accountId
        val title = if (own) "Verify your other device?" else "${request.fromName ?: request.fromUserId} wants to verify with you"
        val text = if (own) {
            "\"${request.deviceName ?: request.deviceId}\" is signed in to your account and asks to be verified. Only accept if that's you."
        } else {
            "Compare emojis to make sure your chats are private."
        }
        val open = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_VERIFICATION)
            .putExtra(MainActivity.EXTRA_ACCOUNT_ID, accountId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        manager.notify(
            tag(slot),
            ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_nectar)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSubText(accountId.takeIf { accounts.slots.value.count { it.userId != null } > 1 })
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                // Requests run out after this long, also while Android has Nectar frozen.
                .setTimeoutAfter(EXPIRES_MS)
                .setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        tag(slot).hashCode(),
                        open,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                .build(),
        )
    }

    private fun clear(slot: AccountSlot) = manager.cancel(tag(slot), ID)

    private fun tag(slot: AccountSlot) = "verify:${slot.id}"

    private companion object {
        const val CHANNEL = "verification"
        const val ID = 1
        const val START_WAIT_MS = 45_000L
        const val RECONNECT_WAIT_MS = 10_000L

        /** The request can be sent a little after the push, and again if the first one was missed. */
        const val REQUEST_WAIT_MS = 45_000L
        const val ANSWER_WAIT_MS = 2 * 60_000L
        const val EXPIRES_MS = 10 * 60_000L
    }
}
