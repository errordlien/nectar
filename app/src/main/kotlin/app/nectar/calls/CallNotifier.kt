package app.nectar.calls

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.ui.shared.marked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What became of a call we rang for; the call screen follows it. */
enum class CallOutcome { Ringing, Missed, Handled }

/**
 * Turns [CallSignal]s into phone-style call notifications: a ringing,
 * full-screen call notification while someone is calling, and a missed-call
 * notification if nobody acts on it.
 *
 * One ring per room at a time; a new ring in the same room replaces the old.
 */
class CallNotifier(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Already in this room's call, in Nectar: a ring for it is just noise. */
    private val isInCall: (ChatKey) -> Boolean = { false },
) {
    private val manager = NotificationManagerCompat.from(context)

    /** Ringing calls by room, with the job that turns them into a missed call. */
    private val ringing = mutableMapOf<ChatKey, Pair<CallSignal, Job>>()

    /** Rooms whose last call was answered, dismissed or marked missed, and when. */
    private val settled = mutableMapOf<ChatKey, Long>()

    /** Rooms with a missed-call notification up, so sign-out can clear them. */
    private val missedPosted = mutableSetOf<ChatKey>()

    private val _outcomes = MutableStateFlow<Map<String, CallOutcome>>(emptyMap())

    /** Recent calls by event id. Lets an open call screen notice the call ended. */
    val outcomes: StateFlow<Map<String, CallOutcome>> = _outcomes.asStateFlow()

    init {
        createChannels()
    }

    /** All of these must be called on the main thread. */
    fun onSignal(call: CallSignal) {
        when (call.phase) {
            CallPhase.Ringing -> {
                // Push and sync can both report the same ring; and a late push
                // must not re-ring a call that was already answered or missed.
                if (call.network == CallNetwork.Matrix && isInCall(call.chat)) return
                if (call.eventId in _outcomes.value || ringing[call.chat]?.first?.eventId == call.eventId) return
                settled.remove(call.chat)
                ring(call)
            }
            // The network says the call stopped; if it was still ringing, it was missed.
            CallPhase.Ended -> ringing.remove(call.chat)?.let { (rang, job) ->
                job.cancel()
                manager.cancel(ringId(call.chat))
                postMissed(rang)
            }
            CallPhase.HandledElsewhere -> if (call.chat in ringing) handled(call.chat)
            CallPhase.Missed -> {
                val rang = ringing.remove(call.chat)
                if (rang != null) {
                    rang.second.cancel()
                    manager.cancel(ringId(call.chat))
                    postMissed(rang.first)
                } else if (!recentlySettled(call.chat, call.timestampMillis)) {
                    // A call log for a call we never rang for (some bridges only log).
                    postMissed(call)
                }
                // Otherwise it's the log for a call already answered, dismissed or missed.
            }
        }
    }

    /** The user picked an option or dismissed the call: stop ringing, no missed call. */
    fun handled(chat: ChatKey) {
        val rang = ringing.remove(chat)
        rang?.second?.cancel()
        manager.cancel(ringId(chat))
        settle(chat, rang?.first?.eventId, CallOutcome.Handled)
    }

    /** Clears a missed-call notification once the user has called back. */
    fun clearMissed(chat: ChatKey) {
        manager.cancel(missedId(chat))
        missedPosted.remove(chat)
    }

    /** [accountId] signed out: stops its ringing and removes its call notifications. */
    fun forget(accountId: String) {
        ringing.filterKeys { it.accountId == accountId }.forEach { (chat, entry) ->
            entry.second.cancel()
            manager.cancel(ringId(chat))
            ringing.remove(chat)
            _outcomes.update { it - entry.first.eventId }
        }
        missedPosted.filter { it.accountId == accountId }.forEach(::clearMissed)
        settled.keys.removeAll { it.accountId == accountId }
    }

    private fun settle(chat: ChatKey, eventId: String?, outcome: CallOutcome) {
        settled[chat] = System.currentTimeMillis()
        eventId?.let { setOutcome(it, outcome) }
    }

    private fun setOutcome(eventId: String, outcome: CallOutcome) = _outcomes.update { current ->
        // Keep the map small; only calls from the last few minutes matter.
        (current - eventId).entries.toList().takeLast(MAX_OUTCOMES - 1).associate { it.key to it.value } +
            (eventId to outcome)
    }

    /** True when this room's last call was dealt with around the time of [atMillis]. */
    private fun recentlySettled(chat: ChatKey, atMillis: Long): Boolean {
        val at = settled[chat] ?: return false
        return atMillis - at < SETTLED_WINDOW_MS && System.currentTimeMillis() - at < SETTLED_WINDOW_MS
    }

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun ring(call: CallSignal) {
        if (!canNotify()) return
        ringing.remove(call.chat)?.second?.cancel()
        val id = ringId(call.chat)
        val caller = person(call)
        // Full screen (phone locked or idle): our call screen with every option.
        val screen = activityIntent(call, IncomingCallActivity.ACTION_SHOW, id)
        // Tapping the notification or Answer goes straight to the network's own app,
        // or into the call for Matrix.
        val answer = handoffIntent(call, id + 1)
        val decline = PendingIntent.getBroadcast(
            context,
            id + 2,
            CallExtras.put(Intent(context, CallActionReceiver::class.java).setAction(CallActionReceiver.ACTION_DISMISS), call),
            PENDING_FLAGS,
        )
        val fullScreen = manager.canUseFullScreenIntent()
        // MatrixRTC rings say when they expire; don't ring past that.
        val ringFor = call.expiresAtMillis
            ?.let { (it - System.currentTimeMillis()).coerceIn(1_000L, RING_TIMEOUT_MS) }
            ?: RING_TIMEOUT_MS

        val builder = NotificationCompat.Builder(context, CHANNEL_RINGING)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(call.callerLabel)
            .setContentText(ringText(call))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(answer)
            .setTimeoutAfter(ringFor)
            .addPerson(caller)
        if (fullScreen) {
            // CallStyle needs a full-screen intent (or a foreground service).
            builder.setFullScreenIntent(screen, true)
                .setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer)
                        .setIsVideo(call.isVideo),
                )
        } else {
            // Android 14+ lets users revoke full-screen intents; fall back to a heads-up.
            builder.addAction(0, if (call.canDecline) "Decline" else "Dismiss", decline)
                .addAction(0, answerLabel(call), answer)
        }
        val notification = builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
        manager.notify(id, notification)

        val timeout = scope.launch {
            delay(ringFor)
            if (ringing[call.chat]?.first?.eventId == call.eventId) {
                ringing.remove(call.chat)
                manager.cancel(id)
                postMissed(call)
            }
        }
        ringing[call.chat] = call to timeout
        setOutcome(call.eventId, CallOutcome.Ringing)
    }

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun postMissed(call: CallSignal) {
        settle(call.chat, call.eventId, CallOutcome.Missed)
        if (!canNotify()) return
        val id = missedId(call.chat)
        val missed = call.copy(phase = CallPhase.Missed)
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(android.R.drawable.sym_call_missed)
            .setContentTitle("Missed ${if (call.isVideo) "video " else ""}call from ${call.callerLabel}")
            .setContentText(missedText(call))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setWhen(call.timestampMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(handoffIntent(missed, id))
            .addAction(0, "More options", activityIntent(missed, IncomingCallActivity.ACTION_SHOW, id + MISSED_OPTIONS_OFFSET))
            .addPerson(person(call))
            .build()
        manager.notify(id, notification)
        missedPosted += call.chat
    }

    private fun canNotify(): Boolean = manager.areNotificationsEnabled()

    private fun activityIntent(call: CallSignal, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            CallExtras.put(
                Intent(context, IncomingCallActivity::class.java)
                    .setAction(action)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                call,
            ),
            PENDING_FLAGS,
        )

    /** Opens the caller's network app with no screen of ours in between; see [CallHandoffActivity]. */
    private fun handoffIntent(call: CallSignal, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            CallExtras.put(
                Intent(context, CallHandoffActivity::class.java)
                    .setAction(ACTION_HANDOFF)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                call,
            ),
            PENDING_FLAGS,
        )

    private fun person(call: CallSignal) = Person.Builder()
        .setName(call.callerLabel)
        .setKey(call.callerId)
        .setImportant(true)
        .build()

    private fun ringText(call: CallSignal): String {
        val kind = if (call.isVideo) "video call" else "call"
        val where = if (call.isDirect) "" else " in ${call.roomName}"
        return when (call.network) {
            CallNetwork.Unknown, CallNetwork.Matrix -> "Incoming $kind$where"
            else -> "Incoming ${call.network.displayName} $kind$where. Tap to answer in ${call.network.displayName}."
        }
    }

    private fun missedText(call: CallSignal) = when (call.network) {
        CallNetwork.Unknown, CallNetwork.Matrix -> "Tap to call back."
        else -> "On ${call.network.displayName}. Tap to call back in ${call.network.displayName}."
    }

    private fun answerLabel(call: CallSignal) = when (call.network) {
        CallNetwork.Unknown -> "Open"
        CallNetwork.Matrix -> "Answer"
        else -> "Answer in ${call.network.displayName}"
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val system = context.getSystemService(NotificationManager::class.java)
        val ringtone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_RINGING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Rings when someone calls you on a bridged network or on Matrix."
                setSound(ringtone, ringAudio)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 1000)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Calls you didn't pick up."
            },
        )
    }

    companion object {
        const val CHANNEL_RINGING = "calls_incoming"
        const val CHANNEL_MISSED = "calls_missed"

        /** Roughly how long WhatsApp and Signal ring before giving up. */
        const val RING_TIMEOUT_MS = 45_000L

        /** A call log this soon after a call was dealt with belongs to that call. */
        private const val SETTLED_WINDOW_MS = 5 * 60 * 1000L
        private const val MAX_OUTCOMES = 20

        private const val ACTION_HANDOFF = "app.nectar.calls.HANDOFF"

        /**
         * Missed-call "More options" request code, kept clear of the ringing
         * codes (multiples of 4 plus 0..3) for every room.
         */
        private const val MISSED_OPTIONS_OFFSET = 0x4000_0000

        private const val PENDING_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        // Ringing uses id, id+1, id+2 as request codes; keep the two ranges apart.
        fun ringId(chat: ChatKey) = (chat.hashCode() and 0x0FFF_FFFF) * 4
        fun missedId(chat: ChatKey) = ringId(chat) + 3
    }
}
