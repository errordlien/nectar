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
 * 2. A chat link (wa.me, signal.me, tg://user, fb-messenger://user) from
 *    their number or network id.
 * 3. Their "Message" row in the phone's contacts, found by number or name.
 *    Covers WhatsApp privacy ids and Signal contacts without a number.
 * 4. A chat link built from a number one of their other linked accounts
 *    revealed. Signal's bridge rarely knows numbers, but their WhatsApp one
 *    usually is their Signal number.
 * 5. The app's home screen.
 *
 * The contact lookups in 1 and 3 also try [otherNumbers] and [otherNames].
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
        otherNumbers: List<String> = emptyList(),
        otherNames: List<String> = emptyList(),
    ): Handoff? {
        val pm = context.packageManager
        val packages = packagesFor(network) ?: return null
        val pkg = packages.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: return null
        val nativeId = userId?.let { NativeLinks.nativeId(it, network) }
        val numbers = (listOfNotNull(phoneNumber) + otherNumbers).distinct()
        val names = (listOfNotNull(name) + otherNames).filter { it.isNotBlank() }.distinct()

        fun firstLink(links: List<String>): Intent? = links.asSequence()
            .map { Intent(Intent.ACTION_VIEW, it.toUri()).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .firstOrNull { it.resolveActivity(pm) != null }

        if (startCall && ContactAppLinks.supports(network)) {
            val action = if (video) ContactAppLinks.Action.VideoCall else ContactAppLinks.Action.VoiceCall
            ContactAppLinks.intent(context, network, action, numbers, nativeId, names)?.let {
                return Handoff(it, HandoffReach.Call)
            }
        }
        firstLink(NativeLinks.chatLinks(network, userId, phoneNumber, roomId))?.let { return Handoff(it, HandoffReach.Chat) }
        if (ContactAppLinks.supports(network)) {
            ContactAppLinks.intent(context, network, ContactAppLinks.Action.Chat, numbers, nativeId, names)?.let {
                return Handoff(it, HandoffReach.Chat)
            }
        }
        firstLink(otherNumbers.flatMap { NativeLinks.chatLinks(network, null, it) })?.let { return Handoff(it, HandoffReach.Chat) }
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
