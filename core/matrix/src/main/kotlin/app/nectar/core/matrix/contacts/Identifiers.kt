package app.nectar.core.matrix.contacts

import java.text.Normalizer

/**
 * Normalisation for the things we match people on. Strong identifiers are
 * URIs: `tel:+61400000000` (E.164) and `mailto:alex@example.org`. Only these
 * merge people automatically.
 */
object Identifiers {

    /**
     * Normalises a phone number to `tel:+<digits>`. Bridges already report
     * international numbers; [defaultCountryCode] (e.g. "61") only applies to
     * national numbers with a trunk 0, like an Australian `0400 000 000`.
     */
    fun phone(raw: String, defaultCountryCode: String? = null): String? {
        val trimmed = raw.trim().removePrefix("tel:")
        if (trimmed.isEmpty()) return null
        // Only separators allowed besides digits and a leading +.
        if (trimmed.any { !it.isDigit() && it !in PHONE_SEPARATORS && it != '+' }) return null
        val plus = trimmed.startsWith("+")
        if (trimmed.lastIndexOf('+') > 0) return null
        var digits = trimmed.filter { it.isDigit() }
        val international = when {
            plus -> true
            digits.startsWith("00") -> { digits = digits.drop(2); true }
            defaultCountryCode != null && digits.startsWith("0") && digits.length >= 9 -> {
                digits = defaultCountryCode + digits.drop(1); true
            }
            else -> false
        }
        if (!international || digits.length !in 7..15 || digits.startsWith("0")) return null
        return "tel:+$digits"
    }

    fun email(raw: String): String? {
        val value = raw.trim().removePrefix("mailto:").lowercase()
        val at = value.indexOf('@')
        if (at <= 0 || at != value.lastIndexOf('@') || '.' !in value.substring(at)) return null
        if (value.any { it.isWhitespace() }) return null
        return "mailto:$value"
    }

    /**
     * Normalises one entry of bridgev2's `com.beeper.bridge.identifiers`
     * (`tel:+…`, `mailto:…`, or network-specific ones we can't match across
     * networks, which are dropped).
     */
    fun fromBridgeIdentifier(raw: String): String? = when {
        raw.startsWith("tel:") -> phone(raw.removePrefix("tel:"))
        raw.startsWith("mailto:") -> email(raw)
        else -> null
    }

    /**
     * Identifiers the ghost's user id gives away. Only WhatsApp is reliable:
     * its classic ghosts are `whatsapp_<international number>`. Newer
     * privacy ids (`whatsapp_lid-…`) carry no number. Other networks use
     * opaque ids (Telegram's are numeric, but they are not phone numbers).
     */
    fun fromGhostUserId(userId: String, network: Network): Set<String> {
        if (network != Network.WhatsApp) return emptySet()
        val local = splitUserId(userId)?.first ?: return emptySet()
        val prefix = network.ghostPrefixes.firstOrNull { local.lowercase().startsWith(it) } ?: return emptySet()
        val rest = local.substring(prefix.length)
        if (rest.isEmpty() || !rest.all { it.isDigit() }) return emptySet()
        return setOfNotNull(phone("+$rest"))
    }

    /**
     * Identifiers from a portal room's `m.bridge` channel id. WhatsApp DMs use
     * the contact's JID, `<number>@s.whatsapp.net`.
     */
    fun fromBridgeChannel(network: Network, channelId: String?): Set<String> {
        if (channelId == null || network != Network.WhatsApp) return emptySet()
        val user = channelId.substringBefore('@')
        if (!channelId.endsWith("@s.whatsapp.net") || !user.all { it.isDigit() }) return emptySet()
        return setOfNotNull(phone("+$user"))
    }

    /**
     * A display name reduced for comparison: case, accents, punctuation and
     * the network tags bridges append ("Alex (WA)", "Alex [Signal]") removed.
     * Null when nothing meaningful is left, or the "name" is just a number.
     */
    fun name(raw: String?): String? {
        if (raw == null) return null
        var value = raw.trim()
        // Strip trailing network tags, possibly several: "Alex (WA) [Signal]".
        while (true) {
            val match = TRAILING_TAG.find(value) ?: break
            val tag = match.groupValues[1].lowercase().filter { it.isLetterOrDigit() }
            if (tag !in NETWORK_TAGS) break
            value = value.substring(0, match.range.first).trimEnd()
        }
        val folded = Normalizer.normalize(value, Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (folded.length < 3 || folded.none { it.isLetter() }) return null
        return folded
    }

    /**
     * A looser match than equal [name]s, for finding someone in the phone's
     * contacts when nothing exact fits: same surname and a first name that
     * is a prefix of the other ("Rob Langford" / "Robert Langford"), or every
     * word of a two-plus-word name inside the other ("Robert Langford" /
     * "Robert J Langford"). Callers only trust it when exactly one contact fits.
     */
    fun namesLikelySame(a: String?, b: String?): Boolean {
        val x = name(a)?.split(' ') ?: return false
        val y = name(b)?.split(' ') ?: return false
        if (x == y) return true
        val (short, long) = if (x.size <= y.size) x to y else y to x
        if (short.size >= 2 && long.containsAll(short)) return true
        if (x.size < 2 || y.size < 2 || x.last() != y.last()) return false
        val f1 = x.first()
        val f2 = y.first()
        return f1.length >= 2 && f2.length >= 2 && (f1.startsWith(f2) || f2.startsWith(f1))
    }

    private const val PHONE_SEPARATORS = " -.()/ "
    private val TRAILING_TAG = Regex("""[(\[]([^()\[\]]{1,20})[)\]]\s*$""")
    private val NETWORK_TAGS: Set<String> = buildSet {
        addAll(listOf("wa", "sms", "rcs", "tg", "fb", "ig", "imsg", "gv", "bridge", "bot"))
        Network.entries.forEach { n ->
            add(n.name.lowercase())
            add(n.label.lowercase().filter { it.isLetterOrDigit() })
            n.bridgeIds.forEach(::add)
        }
    }
}
