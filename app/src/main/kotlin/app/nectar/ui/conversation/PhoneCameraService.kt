package app.nectar.ui.conversation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.nectar.MainActivity
import app.nectar.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The way back from the phone's camera app, which has no "done" button for us:
 * a banner when it opens and again after every shot, that returns to the chat.
 *
 * A foreground service because Android freezes an app that's out of sight
 * within seconds, and it would then miss the shots. [MainActivity] stops it
 * as soon as Nectar is back.
 */
class PhoneCameraService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observer: ContentObserver? = null
    private var looking: Job? = null
    private var giveUp: Job? = null
    private var newestSeen = 0L
    private var shots = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        newestSeen = intent?.getLongExtra(EXTRA_NEWEST_SEEN, 0) ?: 0
        shots = 0
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(null), type)
        } catch (e: RuntimeException) {
            // Android refuses. Going back by hand still works.
            Log.w(TAG, "Couldn't show the way back from the camera", e)
            stopSelf()
            return START_NOT_STICKY
        }
        watch()
        giveUpLater()
        return START_NOT_STICKY
    }

    private fun watch() {
        if (observer != null) return
        observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = look()
        }.also { contentResolver.registerContentObserver(CameraRoll.gallery, true, it) }
    }

    /** One shot changes the gallery several times, so wait for it to settle. */
    private fun look() {
        looking?.cancel()
        looking = scope.launch {
            delay(SETTLE_MS)
            val (found, picture) = withContext(Dispatchers.IO) {
                val found = runCatching { CameraRoll.since(contentResolver, newestSeen) }.getOrDefault(emptyList())
                found to found.lastOrNull()?.let { thumbnail(it.uri) }
            }
            if (found.isEmpty()) return@launch
            newestSeen = found.last().id
            shots += found.size
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(picture))
            giveUpLater()
        }
    }

    /** Whoever hasn't come back or taken anything for a while has moved on. */
    private fun giveUpLater() {
        giveUp?.cancel()
        giveUp = scope.launch {
            delay(GIVE_UP_MS)
            stopSelf()
        }
    }

    private fun thumbnail(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching { contentResolver.loadThumbnail(uri, Size(THUMBNAIL_PX, THUMBNAIL_PX), null) }.getOrNull()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            // High, so it drops down over the camera. Silent, because you're looking right at it.
            NotificationChannel(CHANNEL, "Back from the camera", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Takes you back to your chat after taking photos or videos for it."
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    private fun notification(picture: Bitmap?) = run {
        // Nectar's only main screen: reopening it closes the camera on top of it.
        val back = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_nectar)
            .setLargeIcon(picture)
            .setContentTitle(
                when (shots) {
                    0 -> "Taking photos for your chat"
                    1 -> "1 shot ready to send"
                    else -> "$shots shots ready to send"
                },
            )
            .setContentText(if (shots == 0) "Tap here when you're done" else "Tap to go back to your chat")
            .setContentIntent(back)
            .addAction(0, "Back to Nectar", back)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        observer?.let(contentResolver::unregisterContentObserver)
        scope.cancel()
    }

    companion object {
        private const val TAG = "PhoneCameraService"
        private const val CHANNEL = "camera_return"
        private const val NOTIFICATION_ID = 0xca3e
        private const val EXTRA_NEWEST_SEEN = "newest_seen"
        private const val THUMBNAIL_PX = 256
        private const val SETTLE_MS = 700L
        private const val GIVE_UP_MS = 15 * 60_000L

        /** Call with Nectar in front, just before opening the camera. [newestSeen] is the last thing in the gallery now. */
        fun start(context: Context, newestSeen: Long) {
            try {
                context.startService(Intent(context, PhoneCameraService::class.java).putExtra(EXTRA_NEWEST_SEEN, newestSeen))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Couldn't start", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PhoneCameraService::class.java))
        }
    }
}
