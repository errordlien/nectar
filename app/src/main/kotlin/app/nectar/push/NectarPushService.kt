package app.nectar.push

import app.nectar.NectarApplication
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Receives UnifiedPush events from the user's distributor (ntfy, NextPush,
 * Sunup, …). The connector binds to it inside our own process, so the
 * application (and its session) is already created when these run.
 */
class NectarPushService : PushService() {

    private val push get() = (application as NectarApplication).pushManager

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        push.onNewEndpoint(endpoint.url)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        push.onMessage(message.content)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        push.onRegistrationFailed(reason)
    }

    override fun onUnregistered(instance: String) {
        push.onUnregistered()
    }
}
