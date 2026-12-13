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
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
) {
    private val manager = NotificationManagerCompat.from(context)

    /** Ringing calls by room, with the job that turns them into a missed call. */
    private val ringing = mutableMapOf<String, Pair<CallSignal, Job>>()

    init {
        createChannels()
    }

    /** Must be called on the main thread. */
    fun onSignal(call: CallSignal) {
        when (call.phase) {
            CallPhase.Ringing -> ring(call)
            // Signal tells us when a call stops; if it was still ringing, it was missed.
            CallPhase.Ended -> ringing.remove(call.roomId)?.let { (rang, job) ->
                job.cancel()
                manager.cancel(ringId(call.roomId))
                postMissed(rang)
            }
            CallPhase.Missed -> {
                // A call log after a ring we showed: the ring already became (or will
                // become) a missed call, so don't post a second one.
                if (ringing.remove(call.roomId)?.second?.cancel() != null) manager.cancel(ringId(call.roomId))
                postMissed(call)
            }
        }
    }

    /** The user picked an option or dismissed the call: stop ringing, no missed call. */
    fun handled(roomId: String) {
        ringing.remove(roomId)?.second?.cancel()
        manager.cancel(ringId(roomId))
    }

    /** Clears a missed-call notification once the user has called back. */
    fun clearMissed(roomId: String) = manager.cancel(missedId(roomId))

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun ring(call: CallSignal) {
        if (!canNotify()) return
        ringing.remove(call.roomId)?.second?.cancel()
        val id = ringId(call.roomId)
        val caller = person(call)
        val screen = activityIntent(call, IncomingCallActivity.ACTION_SHOW, id)
        val answer = activityIntent(call, IncomingCallActivity.ACTION_ANSWER, id + 1)
        val decline = PendingIntent.getBroadcast(
            context,
            id + 2,
            CallExtras.put(Intent(context, CallActionReceiver::class.java).setAction(CallActionReceiver.ACTION_DISMISS), call),
            PENDING_FLAGS,
        )
        val fullScreen = manager.canUseFullScreenIntent()

        val builder = NotificationCompat.Builder(context, CHANNEL_RINGING)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(call.callerName)
            .setContentText(ringText(call))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(screen)
            .setTimeoutAfter(RING_TIMEOUT_MS)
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
            builder.addAction(0, "Dismiss", decline)
                .addAction(0, answerLabel(call), answer)
        }
        val notification = builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
        manager.notify(id, notification)

        val timeout = scope.launch {
            delay(RING_TIMEOUT_MS)
            if (ringing[call.roomId]?.first?.eventId == call.eventId) {
                ringing.remove(call.roomId)
                manager.cancel(id)
                postMissed(call)
            }
        }
        ringing[call.roomId] = call to timeout
    }

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun postMissed(call: CallSignal) {
        if (!canNotify()) return
        val id = missedId(call.roomId)
        val missed = call.copy(phase = CallPhase.Missed)
        val notification = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(android.R.drawable.sym_call_missed)
            .setContentTitle("Missed ${if (call.isVideo) "video " else ""}call from ${call.callerName}")
            .setContentText("On ${call.network.displayName}. Tap to call back.")
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setWhen(call.timestampMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(activityIntent(missed, IncomingCallActivity.ACTION_SHOW, id))
            .addPerson(person(call))
            .build()
        manager.notify(id, notification)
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

    private fun person(call: CallSignal) = Person.Builder()
        .setName(call.callerName)
        .setKey(call.callerId)
        .setImportant(true)
        .build()

    private fun ringText(call: CallSignal): String {
        val kind = if (call.isVideo) "video call" else "call"
        val where = if (call.isDirect) "" else " in ${call.roomName}"
        return when (call.network) {
            CallNetwork.Matrix -> "Incoming Matrix $kind$where"
            else -> "Incoming ${call.network.displayName} $kind$where"
        }
    }

    private fun answerLabel(call: CallSignal) =
        if (call.network == CallNetwork.Unknown) "Open" else "Answer in ${call.network.displayName}"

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

        private const val PENDING_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        // Ringing uses id, id+1, id+2 as request codes; keep the two ranges apart.
        fun ringId(roomId: String) = (roomId.hashCode() and 0x0FFF_FFFF) * 4
        fun missedId(roomId: String) = ringId(roomId) + 3
    }
}
