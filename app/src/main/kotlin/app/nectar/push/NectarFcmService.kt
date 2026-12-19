package app.nectar.push

import app.nectar.NectarApplication
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives Google (FCM) pushes relayed by the user's Sygnal gateway. The
 * application, and its session, is created before this runs.
 */
class NectarFcmService : FirebaseMessagingService() {

    private val push get() = (application as NectarApplication).pushManager

    override fun onNewToken(token: String) {
        push.onNewFcmToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        push.onFcmMessage(message.data, message.priority, message.originalPriority)
    }
}
