package app.nectar.push

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.nectar.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Google push (Firebase Cloud Messaging), set up by hand from [BuildConfig]
 * rather than the google-services plugin, so builds without a Firebase
 * project still work and simply use UnifiedPush.
 *
 * FCM only gives Nectar a token. The homeserver can't post to Google itself:
 * it posts to a Matrix push gateway (Sygnal) that holds the Firebase
 * project's service-account key and forwards to FCM.
 */
object GooglePush {

    /** True if this build carries a Firebase project. */
    val isConfigured: Boolean
        get() = BuildConfig.FCM_APP_ID.isNotBlank() &&
            BuildConfig.FCM_API_KEY.isNotBlank() &&
            BuildConfig.FCM_PROJECT_ID.isNotBlank() &&
            BuildConfig.FCM_SENDER_ID.isNotBlank()

    @Volatile
    private var initialized = false

    /** Call from Application.onCreate, before any Firebase service can run. */
    fun init(context: Context) {
        if (!isConfigured || initialized) return
        synchronized(this) {
            if (initialized) return
            runCatching {
                if (FirebaseApp.getApps(context).isEmpty()) {
                    val options = FirebaseOptions.Builder()
                        .setApplicationId(BuildConfig.FCM_APP_ID)
                        .setApiKey(BuildConfig.FCM_API_KEY)
                        .setProjectId(BuildConfig.FCM_PROJECT_ID)
                        .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                        .build()
                    FirebaseApp.initializeApp(context, options)
                }
                initialized = true
            }
        }
    }

    /** True if Google Play services is on this phone (FCM can't work without it). */
    fun hasPlayServices(context: Context): Boolean = try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(PLAY_SERVICES, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(PLAY_SERVICES, 0)
        }
        info.enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** True if Google push can be used here: configured build, Play services, Firebase up. */
    fun isAvailable(context: Context): Boolean {
        if (!isConfigured || !hasPlayServices(context)) return false
        init(context)
        return initialized
    }

    /** Turns token refreshes on or off (off while the user picked UnifiedPush or switched push off). */
    fun setEnabled(enabled: Boolean) {
        if (!initialized) return
        runCatching { FirebaseMessaging.getInstance().isAutoInitEnabled = enabled }
    }

    /** This install's FCM token, which becomes the pusher's pushkey. */
    suspend fun token(): String {
        check(initialized) { "Google push isn't set up in this build." }
        val task = FirebaseMessaging.getInstance().token
        return suspendCancellableCoroutine { cont ->
            task.addOnCompleteListener { done ->
                if (done.isSuccessful && done.result != null) {
                    cont.resume(done.result)
                } else {
                    cont.resumeWithException(done.exception ?: IllegalStateException("No FCM token"))
                }
            }
        }
    }

    /** Drops the token, so Google stops delivering to this install. */
    fun deleteToken() {
        if (!initialized) return
        runCatching { FirebaseMessaging.getInstance().deleteToken() }
    }

    /** What the Notifications screen calls this push service. */
    const val LABEL = "Google (Firebase)"

    private const val PLAY_SERVICES = "com.google.android.gms"
}
