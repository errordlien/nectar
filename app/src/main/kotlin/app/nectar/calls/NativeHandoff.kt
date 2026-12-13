package app.nectar.calls

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.nectar.core.matrix.calls.NativeLinks
import app.nectar.core.matrix.contacts.Network

/**
 * How far a hand-off to another app gets: straight into a call, into the
 * person's chat (call button one tap away), or only the app's home screen.
 */
enum class HandoffReach { Call, Chat, AppHome }

data class Handoff(val intent: Intent, val reach: HandoffReach)

/**
 * Builds the best intent for reaching one person in their network's own app.
 * Shared by the chat call button and the incoming-call screen.
 *
 * Best first:
 * 1. Their "Voice call" row in the phone's contacts (WhatsApp, Signal,
 *    Telegram add these). Starts the call. Needs the contacts permission.
 * 2. A chat link (wa.me, signal.me, tg://user, m.me) from their number or
 *    network id.
 * 3. Their "Message" row in the phone's contacts, found by number or name.
 *    Covers WhatsApp privacy ids and Signal contacts without a number.
 * 4. The app's home screen.
 */
object NativeHandoff {

    fun build(
        context: Context,
        network: Network,
        userId: String?,
        phoneNumber: String?,
        name: String?,
        startCall: Boolean,
        video: Boolean = false,
        roomId: String? = null,
    ): Handoff? {
        val pm = context.packageManager
        val packages = packagesFor(network) ?: return null
        val pkg = packages.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: return null
        val nativeId = userId?.let { NativeLinks.nativeId(it, network) }

        if (startCall && ContactAppLinks.supports(network)) {
            val action = if (video) ContactAppLinks.Action.VideoCall else ContactAppLinks.Action.VoiceCall
            ContactAppLinks.intent(context, network, action, phoneNumber, nativeId, name)?.let {
                return Handoff(it, HandoffReach.Call)
            }
        }
        NativeLinks.chatLink(network, userId, phoneNumber, roomId)?.let { link ->
            val intent = Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(pm) != null) return Handoff(intent, HandoffReach.Chat)
        }
        if (ContactAppLinks.supports(network)) {
            ContactAppLinks.intent(context, network, ContactAppLinks.Action.Chat, phoneNumber, nativeId, name)?.let {
                return Handoff(it, HandoffReach.Chat)
            }
        }
        return pm.getLaunchIntentForPackage(pkg)?.let { Handoff(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), HandoffReach.AppHome) }
    }

    fun packagesFor(network: Network): List<String>? = when (network) {
        Network.WhatsApp -> CallRedirector.WHATSAPP_PACKAGES
        Network.Signal -> CallRedirector.SIGNAL_PACKAGES
        Network.Telegram -> CallRedirector.TELEGRAM_PACKAGES
        Network.Messenger -> CallRedirector.MESSENGER_PACKAGES
        Network.Instagram -> CallRedirector.INSTAGRAM_PACKAGES
        Network.Matrix -> CallRedirector.ELEMENT_PACKAGES
        else -> null
    }

    /** What to tell the user under the option, so a chat-only hand-off isn't a surprise. */
    fun describe(reach: HandoffReach, appName: String): String = when (reach) {
        HandoffReach.Call -> "Starts the call in $appName"
        HandoffReach.Chat -> "Opens their $appName chat, then tap call"
        HandoffReach.AppHome -> "Opens $appName (couldn't find this contact in it)"
    }
}
