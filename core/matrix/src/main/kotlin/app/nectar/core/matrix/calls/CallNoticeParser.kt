package app.nectar.core.matrix.calls

/**
 * Recognises call notices that bridges post, without any SDK or Android
 * types so it can be unit tested on the JVM.
 *
 * mautrix bridgev2 bridges mark call notices with Beeper's
 * `com.beeper.action_message` extension (`{"type": "call", "call_type":
 * "voice"|"video"}`). The body tells us what happened:
 *
 * - WhatsApp: "Incoming call. Use the WhatsApp app to answer." /
 *   "Incoming video call. Use the WhatsApp app to answer."
 * - Signal: "Incoming call" while ringing, "Call ended" afterwards.
 * - Meta (Messenger/Instagram): call logs such as "Missed video call".
 *
 * In encrypted rooms the extension may not be visible to us, so the body
 * alone is matched too, but more strictly.
 *
 * Anyone can type "Incoming call" or forge the extension, so a sender must
 * also look like a bridge: on the user's own homeserver (where their bridges
 * live) and, for untagged messages, with a known bridge ghost prefix.
 */
object CallNoticeParser {

    /** What the parser needs from one `m.room.message` event. */
    data class Input(
        val senderId: String,
        val msgtype: String?,
        val body: String?,
        /** `content["com.beeper.action_message"]["type"]`, if present. */
        val actionType: String?,
        /** `content["com.beeper.action_message"]["call_type"]`, if present. */
        val callType: String?,
        val timestampMillis: Long,
    )

    data class Result(
        val network: CallNetwork,
        val phase: CallPhase,
        val isVideo: Boolean,
        val phoneNumber: String?,
    )

    /**
     * How old a ringing notice may be and still ring. WhatsApp's bridge drops
     * call events older than 15 minutes; we're stricter because a call that
     * started more than a couple of minutes ago has almost certainly stopped.
     */
    const val MAX_RINGING_AGE_MS = 2 * 60 * 1000L

    private val strictBodies = listOf(
        Regex("""^Incoming (?:(voice|video|audio) )?call\. Use the (.+?) app to answer\.?$""", RegexOption.IGNORE_CASE),
        Regex("""^Incoming (?:(voice|video|audio) )?call$""", RegexOption.IGNORE_CASE),
    )

    /**
     * @param followUp true when [input] comes from the same ghost, in the same
     *   room, shortly after a ring we already trust. Signal's "Call ended"
     *   notice carries no extension, so it's only accepted then.
     */
    fun parse(input: Input, ownUserId: String, nowMillis: Long, followUp: Boolean = false): Result? {
        if (input.senderId == ownUserId) return null
        if (serverOf(input.senderId) != serverOf(ownUserId)) return null
        if (input.msgtype != null && input.msgtype != "m.text" && input.msgtype != "m.notice") return null
        val body = input.body?.trim().orEmpty()
        val tagged = input.actionType == "call"
        val strictMatch = strictBodies.firstNotNullOfOrNull { it.matchEntire(body) }
        val endedFollowUp = followUp && body.equals("Call ended", ignoreCase = true)
        if (!tagged && strictMatch == null && !endedFollowUp) return null
        if (!tagged && ghostNetworkOf(input.senderId) == null) return null

        val lower = body.lowercase()
        val phase = when {
            lower.startsWith("incoming") -> CallPhase.Ringing
            lower.startsWith("missed") || lower.contains("missed call") -> CallPhase.Missed
            lower.startsWith("call ended") -> CallPhase.Ended
            // "Started a call" (sent from your own phone), "Audio call" logs, etc.
            else -> return null
        }
        if (phase == CallPhase.Ringing && nowMillis - input.timestampMillis > MAX_RINGING_AGE_MS) return null

        val isVideo = input.callType == "video" || strictMatch?.groupValues?.getOrNull(1) == "video" ||
            lower.contains("video call")
        val network = networkOf(input.senderId, strictMatch?.groupValues?.getOrNull(2))
        return Result(network, phase, isVideo, phoneNumberOf(input.senderId, network))
    }

    /**
     * Guesses the network from the bridge ghost's localpart (the mautrix
     * defaults are `whatsapp_…`, `signal_…`, `meta_…`/`instagram_…`/
     * `facebook_…`, `telegram_…`), or from the app named in the body.
     */
    fun networkOf(senderId: String, appNamedInBody: String? = null): CallNetwork {
        ghostNetworkOf(senderId)?.let { return it }
        return when (appNamedInBody?.lowercase()) {
            "whatsapp" -> CallNetwork.WhatsApp
            "signal" -> CallNetwork.Signal
            "messenger" -> CallNetwork.Messenger
            "instagram" -> CallNetwork.Instagram
            "telegram" -> CallNetwork.Telegram
            else -> CallNetwork.Unknown
        }
    }

    private fun ghostNetworkOf(senderId: String): CallNetwork? {
        val localpart = senderId.removePrefix("@").substringBefore(':').lowercase()
        return when {
            localpart.startsWith("whatsapp_") -> CallNetwork.WhatsApp
            localpart.startsWith("signal_") -> CallNetwork.Signal
            localpart.startsWith("instagram_") || localpart.startsWith("ig_") -> CallNetwork.Instagram
            localpart.startsWith("meta_") || localpart.startsWith("facebook_") ||
                localpart.startsWith("messenger_") || localpart.startsWith("fb_") -> CallNetwork.Messenger
            localpart.startsWith("telegram_") -> CallNetwork.Telegram
            else -> null
        }
    }

    private fun serverOf(userId: String): String = userId.substringAfter(':', "").lowercase()

    /**
     * WhatsApp ghosts for phone-number contacts are `whatsapp_<digits>`. Newer
     * privacy-preserving ids (`whatsapp_lid-…`) don't reveal a number.
     */
    fun phoneNumberOf(senderId: String, network: CallNetwork): String? {
        if (network != CallNetwork.WhatsApp) return null
        val id = senderId.removePrefix("@").substringBefore(':').substringAfter('_')
        return if (id.length in 6..15 && id.all(Char::isDigit)) "+$id" else null
    }
}
