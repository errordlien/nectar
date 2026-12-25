package app.nectar.core.matrix.push

import app.nectar.core.matrix.calls.CallSignal
import app.nectar.core.matrix.honeycomb.BridgeAlert

/** What a push turned out to be, once the event was fetched and decrypted. */
sealed interface PushNotification {
    val roomId: String
    val eventId: String

    /** A call (bridged notice or MatrixRTC ring): goes to call redirect. */
    data class Call(val signal: CallSignal) : PushNotification {
        override val roomId get() = signal.roomId
        override val eventId get() = signal.eventId
    }

    data class Message(
        override val roomId: String,
        override val eventId: String,
        val roomName: String,
        val roomAvatarUrl: String?,
        val isDirect: Boolean,
        val senderId: String,
        val senderName: String,
        val senderAvatarUrl: String?,
        /** A short, plain-text preview ("Sent a photo" for media). */
        val body: String,
        val timestampMillis: Long,
        /** False when push rules say "notify silently". */
        val isNoisy: Boolean,
        val mentionsMe: Boolean,
        /** Set when this is Honeycomb reporting a problem with a bridge. */
        val bridgeAlert: BridgeAlert? = null,
    ) : PushNotification {
        /** Bridges name a one-to-one chat after the other person, so that name changes with it. */
        internal fun withSenderNamed(name: String): Message =
            copy(senderName = name, roomName = if (roomName == senderName) name else roomName)
    }

    data class Invite(
        override val roomId: String,
        override val eventId: String,
        val roomName: String,
        val isDirect: Boolean,
        val inviterName: String,
    ) : PushNotification

    /**
     * Something new arrived but the event couldn't be fetched or decrypted
     * (offline, the SDK couldn't find it, or the session wasn't ready in time).
     */
    data class Fallback(
        override val roomId: String,
        override val eventId: String,
    ) : PushNotification
}
