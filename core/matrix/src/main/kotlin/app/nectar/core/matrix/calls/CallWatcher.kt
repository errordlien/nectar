package app.nectar.core.matrix.calls

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.NotificationEvent
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.RtcCallIntent
import org.matrix.rustcomponents.sdk.RtcNotificationType
import org.matrix.rustcomponents.sdk.SyncNotificationListener
import org.matrix.rustcomponents.sdk.TimelineEventContent

/**
 * Watches sync for call activity and turns it into [CallSignal]s.
 *
 * It hooks the SDK's sync notification handler, which fires for every event
 * that the user's push rules say should notify. So a muted room won't ring,
 * which is what you'd expect, and Nectar doesn't have to subscribe to every
 * room's timeline.
 *
 * This only runs while Nectar is syncing. Until push (UnifiedPush) lands, a
 * call that arrives while the app is fully stopped won't ring.
 */
class CallWatcher internal constructor(private val ownUserId: String) {

    private val _signals = MutableSharedFlow<CallSignal>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Calls as they happen. Hot; nothing is replayed to late collectors. */
    val signals: SharedFlow<CallSignal> = _signals.asSharedFlow()

    @Volatile private var closed = false

    internal suspend fun attach(client: Client) {
        client.registerNotificationHandler(object : SyncNotificationListener {
            override fun onNotification(notification: NotificationItem, roomId: String) {
                if (closed) return
                val signal = try {
                    toSignal(notification, roomId)
                } catch (_: Exception) {
                    // A malformed event must never break sync callbacks.
                    null
                }
                signal?.let(_signals::tryEmit)
            }
        })
    }

    internal fun close() {
        closed = true
    }

    private fun toSignal(item: NotificationItem, roomId: String): CallSignal? {
        val event = (item.event as? NotificationEvent.Timeline)?.event ?: return null
        val content = (event.content() as? TimelineEventContent.MessageLike)?.content ?: return null
        val senderId = event.senderId()
        val timestamp = event.timestamp().toLong()
        val now = System.currentTimeMillis()

        val (network, phase, isVideo, phone) = when (content) {
            is MessageLikeEventContent.RtcNotification -> {
                // Native MatrixRTC call. Only "ring" is a call meant to ring the phone.
                if (content.notificationType != RtcNotificationType.RING) return null
                if (senderId == ownUserId || content.expirationTs.toLong() < now) return null
                CallNoticeParser.Result(CallNetwork.Matrix, CallPhase.Ringing, content.callIntent == RtcCallIntent.VIDEO, null)
            }
            is MessageLikeEventContent.RoomMessage -> {
                val (msgtype, body) = when (val type = content.messageType) {
                    is MessageType.Text -> "m.text" to type.content.body
                    is MessageType.Notice -> "m.notice" to type.content.body
                    else -> return null
                }
                val action = actionMessageOf(item.rawEvent)
                CallNoticeParser.parse(
                    CallNoticeParser.Input(senderId, msgtype, body, action?.first, action?.second, timestamp),
                    ownUserId = ownUserId,
                    nowMillis = now,
                ) ?: return null
            }
            else -> return null
        }

        val sender = item.senderInfo
        val room = item.roomInfo
        return CallSignal(
            roomId = roomId,
            eventId = event.eventId(),
            roomName = room.displayName,
            isDirect = room.isDirect,
            callerId = senderId,
            callerName = sender.displayName ?: room.displayName.takeIf { room.isDirect } ?: senderId,
            callerAvatarUrl = sender.avatarUrl ?: room.avatarUrl,
            network = network,
            phase = phase,
            isVideo = isVideo,
            timestampMillis = timestamp,
            phoneNumber = phone,
        )
    }

    /**
     * Reads Beeper's `com.beeper.action_message` from the raw event. In an
     * encrypted room the raw event may be the ciphertext, in which case this
     * returns null and the parser falls back to matching the body.
     */
    private fun actionMessageOf(rawEvent: String): Pair<String?, String?>? = try {
        JSONObject(rawEvent).optJSONObject("content")
            ?.optJSONObject(ACTION_MESSAGE_KEY)
            ?.let { it.optString("type").ifEmpty { null } to it.optString("call_type").ifEmpty { null } }
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val ACTION_MESSAGE_KEY = "com.beeper.action_message"
    }
}
