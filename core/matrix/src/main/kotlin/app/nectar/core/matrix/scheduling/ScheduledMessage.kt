package app.nectar.core.matrix.scheduling

import app.nectar.core.matrix.mentions.MentionSpan

/**
 * A message waiting to go out. Kept on the device whichever path sends it:
 * the server has no "list my delayed events" call in the SDK yet, and the UI
 * needs the text to show and edit anyway.
 */
data class ScheduledMessage(
    val id: String,
    val roomId: String,
    val roomName: String,
    val body: String,
    val sendAtMillis: Long,
    val delivery: Delivery,
    /** Why the last attempt failed, for on-device sends that keep retrying. */
    val lastError: String? = null,
    /** The people named in [body]. */
    val mentions: List<MentionSpan> = emptyList(),
) {
    sealed interface Delivery {
        /** Held by the homeserver (MSC4140); goes out even if this phone is off. */
        data class Server(val delayId: String) : Delivery

        /** Held on this phone and sent by a background job at [sendAtMillis]. */
        data class Device(val reason: String?) : Delivery
    }
}
