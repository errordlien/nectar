package app.nectar.calls.matrix

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.nectar.NectarApplication
import app.nectar.R
import app.nectar.core.matrix.accounts.ChatKey
import kotlinx.coroutines.CompletableDeferred

/**
 * Keeps a call alive (and allowed to use the microphone, camera and screen)
 * while its screen isn't in front, behind the "ongoing call" notification.
 */
class MatrixCallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = (application as NectarApplication).matrixCalls
        if (intent?.action == ACTION_HANG_UP) {
            controller.hangUp()
            return START_NOT_STICKY
        }
        val chat = ChatKey.parse(intent?.getStringExtra(EXTRA_CHAT).orEmpty())
        val name = intent?.getStringExtra(EXTRA_NAME).orEmpty()
        val sharing = intent?.getBooleanExtra(EXTRA_SHARING, false) == true
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(chat, name, sharing), types(sharing))
            ready?.complete(Unit)
        } catch (e: RuntimeException) {
            // Android refuses (say, the app slipped into the background first).
            ready?.completeExceptionally(e)
            stopSelf()
        }
        // The call may have ended before this ran.
        if (controller.current.value == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun types(sharing: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // Older versions only care about the type for screen capture.
            return if (sharing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        // Claiming the camera without the permission is a crash on Android 14.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (sharing) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        return types
    }

    private fun notification(chat: ChatKey, name: String, sharing: Boolean) = run {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Ongoing calls", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while you're in a Matrix call."
            },
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            MatrixCallController.intent(this, chat, video = false),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hangUp = PendingIntent.getService(
            this,
            1,
            Intent(this, MatrixCallService::class.java).setAction(ACTION_HANG_UP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_nectar)
            .setContentTitle(name)
            .setContentText(if (sharing) "In a call, sharing your screen" else "In a call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .setOngoing(true)
            .setUsesChronometer(true)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(Person.Builder().setName(name.ifBlank { "Call" }).build(), hangUp))
            .build()
    }

    companion object {
        private const val CHANNEL = "calls_ongoing"
        private const val NOTIFICATION_ID = 0x7ca11
        private const val ACTION_HANG_UP = "app.nectar.calls.HANG_UP"
        private const val EXTRA_CHAT = "chat"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_SHARING = "sharing"

        private var ready: CompletableDeferred<Unit>? = null

        /**
         * Starts the service or changes what it's allowed to do, and waits
         * until that has taken effect. Main thread only, with the call screen
         * in front: Android doesn't allow it from the background.
         */
        suspend fun run(context: Context, call: ActiveCall, sharing: Boolean) {
            val started = CompletableDeferred<Unit>()
            ready = started
            ContextCompat.startForegroundService(
                context,
                Intent(context, MatrixCallService::class.java)
                    .putExtra(EXTRA_CHAT, call.chat.tag)
                    .putExtra(EXTRA_NAME, call.roomName)
                    .putExtra(EXTRA_SHARING, sharing),
            )
            started.await()
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MatrixCallService::class.java))
        }
    }
}
