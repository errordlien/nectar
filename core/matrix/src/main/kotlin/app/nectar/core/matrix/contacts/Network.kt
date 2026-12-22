package app.nectar.core.matrix.contacts

/**
 * The chat network an identity lives on. Matrix is "native"; everything else
 * reaches us through a mautrix bridge as ghost users (`@whatsapp_…:server`).
 */
enum class Network(
    val label: String,
    /** Default ghost localpart prefixes of the mautrix bridge for this network. */
    internal val ghostPrefixes: List<String>,
    /**
     * Ids the bridges use for themselves: bridgev2's `com.beeper.bridge.service`
     * / `network` profile fields and the `protocol.id` of `m.bridge` room state.
     */
    internal val bridgeIds: List<String>,
) {
    Matrix("Matrix", emptyList(), emptyList()),
    WhatsApp("WhatsApp", listOf("whatsapp_"), listOf("whatsapp")),
    Signal("Signal", listOf("signal_"), listOf("signal")),
    Telegram("Telegram", listOf("telegram_"), listOf("telegram")),
    /**
     * mautrix-meta: one bridge for both Messenger and Instagram. Its ghosts
     * (`meta_<id>`), profile fields (service `facebookgo`, network `facebook`)
     * and portal state look the same for either, so Nectar can't tell which
     * app a contact is on and labels them "Meta".
     */
    Messenger("Meta", listOf("meta_", "facebook_", "messenger_", "fbmessenger_", "fb_"), listOf("facebook", "facebookgo", "messenger", "meta")),

    /** The older Instagram-only bridges (mautrix-instagram), which used their own prefix. */
    Instagram("Instagram", listOf("instagram_", "instagramgo_"), listOf("instagram", "instagramgo")),
    GoogleMessages("SMS/RCS", listOf("gmessages_"), listOf("gmessages", "googlemessages")),
    GoogleVoice("Google Voice", listOf("gvoice_"), listOf("gvoice", "googlevoice")),
    GoogleChat("Google Chat", listOf("googlechat_"), listOf("googlechat")),
    IMessage("iMessage", listOf("imessage_", "imessagego_", "bluebubbles_"), listOf("imessage", "imessagego", "bluebubbles")),
    Discord("Discord", listOf("discord_"), listOf("discord", "discordgo")),
    Slack("Slack", listOf("slack_"), listOf("slack", "slackgo")),
    LinkedIn("LinkedIn", listOf("linkedin_"), listOf("linkedin")),
    Twitter("X", listOf("twitter_"), listOf("twitter")),
    Bluesky("Bluesky", listOf("bluesky_"), listOf("bluesky")),
    Line("LINE", listOf("line_"), listOf("line")),
    Unknown("Bridge", emptyList(), emptyList()),
    ;

    companion object {
        /** Maps a bridge's self-reported id (profile service field or `m.bridge` protocol). */
        fun fromBridgeId(id: String?): Network? {
            val key = id?.lowercase()?.trim() ?: return null
            if (key.isEmpty()) return null
            return entries.firstOrNull { key in it.bridgeIds }
        }

        /**
         * Which network a room is bridged to, guessed from its bridge bot
         * (service members) or ghost heroes. Null for plain Matrix rooms.
         */
        fun forRoom(room: app.nectar.core.matrix.rooms.RoomSummary, ownUserId: String): Network? =
            forRoom(room.serviceMemberIds, room.heroIds, ownUserId)

        fun forRoom(serviceMemberIds: List<String>, heroIds: List<String>, ownUserId: String): Network? {
            val ownServer = splitUserId(ownUserId)?.second
            serviceMemberIds.forEach { id -> botNetwork(id)?.let { return it } }
            heroIds.forEach { id ->
                botNetwork(id)?.let { return it }
                val n = fromUserId(id, ownServer)
                if (n != Matrix) return n
            }
            return null
        }

        /** `@whatsappbot:server` → WhatsApp. */
        internal fun botNetwork(userId: String): Network? {
            val local = splitUserId(userId)?.first?.lowercase() ?: return null
            if (!local.endsWith("bot")) return null
            val stem = local.removeSuffix("bot").trimEnd('_', '-', '.')
            return entries.firstOrNull { n -> n != Unknown && (n.bridgeIds.any { it == stem } || n.ghostPrefixes.any { it.trimEnd('_') == stem }) }
        }

        /**
         * Guesses from the user id alone. Only ids on [ownServer] can be ghosts of
         * our bridges; anything else is a real Matrix account elsewhere.
         */
        fun fromUserId(userId: String, ownServer: String?): Network {
            val (localpart, server) = splitUserId(userId) ?: return Matrix
            if (ownServer != null && !server.equals(ownServer, ignoreCase = true)) return Matrix
            val lower = localpart.lowercase()
            return entries.firstOrNull { network -> network.ghostPrefixes.any { lower.startsWith(it) } } ?: Matrix
        }
    }
}

/** `@local:server` → (local, server); null if it isn't shaped like a user id. */
internal fun splitUserId(userId: String): Pair<String, String>? {
    if (!userId.startsWith("@")) return null
    val colon = userId.indexOf(':')
    if (colon <= 1 || colon == userId.length - 1) return null
    return userId.substring(1, colon) to userId.substring(colon + 1)
}

/**
 * True for bridge bots and other service accounts that sit in portal rooms
 * (`@whatsappbot:server`, `@signalbot:server`, …) and must never be treated as
 * the person you're talking to.
 */
internal fun looksLikeBridgeBot(userId: String): Boolean {
    val local = splitUserId(userId)?.first?.lowercase() ?: return false
    if (!local.endsWith("bot")) return false
    val stem = local.removeSuffix("bot").trimEnd('_', '-', '.')
    return Network.entries.any { n -> n.bridgeIds.any { it == stem } || n.ghostPrefixes.any { it.trimEnd('_') == stem } }
}
