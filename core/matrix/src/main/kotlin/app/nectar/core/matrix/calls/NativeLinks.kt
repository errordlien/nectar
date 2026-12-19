package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.Identifiers
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.splitUserId

/**
 * Turns what we know about a bridged contact (ghost id, phone number) into the
 * ids and links the network's own app understands. Pure, so it's tested
 * without Android.
 */
object NativeLinks {

    /**
     * The contact's id on their own network, from the ghost's user id, when the
     * bridge uses it verbatim: Telegram user ids (`telegram_123`), Meta user ids
     * (`meta_100…`), WhatsApp phone JIDs (`whatsapp_61400…`). Null for opaque ids
     * like Signal's UUIDs or WhatsApp's `lid-…` privacy ids, and for plain Matrix.
     */
    fun nativeId(userId: String, network: Network): String? {
        if (network == Network.Matrix || network == Network.Unknown) return null
        val local = splitUserId(userId)?.first?.lowercase() ?: return null
        val prefix = network.ghostPrefixes.firstOrNull { local.startsWith(it) }
        // A bridge with a custom username template (`fbmessenger_{{.}}`) still
        // ends the localpart with the id: take the digits after the last `_`.
        val rest = if (prefix != null) local.substring(prefix.length) else local.substringAfterLast('_', "")
        return rest.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    /**
     * The contact's phone number in E.164 (`+61…`): from the bridge's
     * identifiers first, then (WhatsApp only) the ghost id itself.
     */
    fun phoneNumber(userId: String?, network: Network?, identifiers: Collection<String>): String? {
        identifiers.firstOrNull { it.startsWith("tel:") }?.let { return it.removePrefix("tel:") }
        if (userId == null || network == null) return null
        return Identifiers.fromGhostUserId(userId, network).firstOrNull()?.removePrefix("tel:")
    }

    /**
     * The best link that opens a chat with this contact in the network's own
     * app, or null when nothing we know can address them (the app then opens
     * on its home screen, or the Android contacts lookup finds them by name).
     */
    fun chatLink(network: Network, userId: String?, phoneNumber: String?, roomId: String? = null): String? =
        chatLinks(network, userId, phoneNumber, roomId).firstOrNull()

    /**
     * Every link that might open this contact's chat, best first. The caller
     * uses the first one the installed app handles.
     */
    fun chatLinks(network: Network, userId: String?, phoneNumber: String?, roomId: String? = null): List<String> {
        val digits = phoneNumber?.removePrefix("+")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val native = userId?.let { nativeId(it, network) }
        return when (network) {
            Network.WhatsApp -> listOfNotNull((digits ?: native)?.let { "https://wa.me/$it" })
            // Signal's ids are UUIDs, so only a number addresses them. Signal opens
            // signal.me/#p/+<e164> itself and says so if the number isn't on Signal.
            Network.Signal -> listOfNotNull(digits?.let { "https://signal.me/#p/+$it" })
            // tg://user?id= works for anyone your account has talked to, which is
            // everyone in a bridged DM; resolve?phone= also works for contacts.
            Network.Telegram -> listOfNotNull(native?.let { "tg://user?id=$it" }, digits?.let { "tg://resolve?phone=$it" })
            // Messenger's own scheme goes straight to the thread. m.me is an https
            // link the app may not claim (a browser then gets it), so it's second.
            Network.Messenger -> native?.let { listOf("fb-messenger://user/$it", "https://m.me/$it") }.orEmpty()
            Network.Matrix -> listOfNotNull((roomId ?: userId)?.let { "https://matrix.to/#/$it" })
            else -> emptyList()
        }
    }
}
