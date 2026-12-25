package app.nectar.core.matrix.calls

/**
 * Which network a call came in on. Bridges can't carry the audio, so this
 * decides where Nectar redirects the user to actually take the call.
 */
enum class CallNetwork(val displayName: String) {
    WhatsApp("WhatsApp"),
    Signal("Signal"),
    Messenger("Messenger"),
    Instagram("Instagram"),
    Telegram("Telegram"),

    /** A native Matrix (MatrixRTC / Element Call) call. */
    Matrix("Matrix"),

    /** A bridge we don't recognise; we can still ring, just not deep-link. */
    Unknown("another network"),
}

enum class CallPhase {
    /** Someone is calling right now. */
    Ringing,

    /** The network says the call is over (only some bridges report this). */
    Ended,

    /** You answered or declined it on another device. */
    HandledElsewhere,

    /** A call log entry saying the call was missed. */
    Missed,
}

/**
 * A call-related event Nectar noticed in a room: a bridge's "Incoming call"
 * notice, a bridged call log, or a MatrixRTC ring.
 */
data class CallSignal(
    /** The signed-in account that received the call; actions check it still matches. */
    val accountId: String,
    val roomId: String,
    val eventId: String,
    val roomName: String,
    val isDirect: Boolean,
    /** Matrix id of whoever is calling (a bridge ghost for bridged calls). */
    val callerId: String,
    val callerName: String,
    val callerAvatarUrl: String?,
    val network: CallNetwork,
    val phase: CallPhase,
    val isVideo: Boolean,
    val timestampMillis: Long,
    /**
     * The caller's phone number in E.164 form, when the bridge ghost id reveals
     * it (WhatsApp ghosts are usually `whatsapp_<number>`). Lets the user call
     * back over the phone network.
     */
    val phoneNumber: String?,
    /** When the caller's side stops ringing, if the event says (MatrixRTC does). */
    val expiresAtMillis: Long? = null,
    /** The name you gave the caller. [callerName] stays what their network calls them, to find them in its app. */
    val customName: String? = null,
) {
    /** Who to say is calling. */
    val callerLabel: String get() = customName ?: callerName
}
