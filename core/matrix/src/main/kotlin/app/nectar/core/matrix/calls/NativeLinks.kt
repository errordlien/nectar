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
        val prefix = network.ghostPrefixes.firstOrNull { local.startsWith(it) } ?: return null
        val rest = local.substring(prefix.length)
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
     * A link that opens a chat with this contact in the network's own app, or
     * null when nothing we know can address them (the app then opens on its
     * home screen, or the Android contacts lookup finds them by name).
     */
    fun chatLink(network: Network, userId: String?, phoneNumber: String?, roomId: String? = null): String? {
        val digits = phoneNumber?.removePrefix("+")?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val native = userId?.let { nativeId(it, network) }
        return when (network) {
            Network.WhatsApp -> (digits ?: native)?.let { "https://wa.me/$it" }
            Network.Signal -> digits?.let { "https://signal.me/#p/+$it" }
            // tg://user?id= works for anyone your account has talked to, which is
            // everyone in a bridged DM; resolve?phone= also works for contacts.
            Network.Telegram -> native?.let { "tg://user?id=$it" } ?: digits?.let { "tg://resolve?phone=$it" }
            Network.Messenger -> native?.let { "https://m.me/$it" }
            Network.Matrix -> (roomId ?: userId)?.let { "https://matrix.to/#/$it" }
            else -> null
        }
    }
}
