package app.nectar.core.matrix.calls

import org.json.JSONObject
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.NotificationEvent
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.RtcCallIntent
import org.matrix.rustcomponents.sdk.RtcNotificationType
import org.matrix.rustcomponents.sdk.TimelineEventContent

/**
 * Recognises calls in notification items. Shared by sync ([CallWatcher]) and
 * push, so a call rings the same way whether or not the app was running.
 */
object NotificationCalls {

    private const val ACTION_MESSAGE_KEY = "com.beeper.action_message"

    /** The call [item] announces, or null if it isn't a call. */
    fun signalOf(item: NotificationItem, roomId: String, ownUserId: String): CallSignal? {
        val event = (item.event as? NotificationEvent.Timeline)?.event ?: return null
        val content = (event.content() as? TimelineEventContent.MessageLike)?.content ?: return null
        val senderId = event.senderId()
        val timestamp = event.timestamp().toLong()
        val now = System.currentTimeMillis()
        var expiresAt: Long? = null

        val result = when (content) {
            is MessageLikeEventContent.RtcNotification -> {
                // Native MatrixRTC call. Only "ring" is a call meant to ring the phone.
                if (content.notificationType != RtcNotificationType.RING) return null
                expiresAt = content.expirationTs.toLong()
                if (senderId == ownUserId || expiresAt <= now) return null
                CallNoticeParser.Result(CallNetwork.Matrix, CallPhase.Ringing, content.callIntent == RtcCallIntent.VIDEO, null)
            }
            is MessageLikeEventContent.RoomMessage -> {
                val (msgtype, body) = when (val type = content.messageType) {
                    is MessageType.Text -> "m.text" to type.content.body
                    is MessageType.Notice -> "m.notice" to type.content.body
                    else -> return null
                }
                val action = actionMessageOf(runCatching { JSONObject(item.rawEvent).optJSONObject("content") }.getOrNull())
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
            accountId = ownUserId,
            roomId = roomId,
            eventId = event.eventId(),
            roomName = room.displayName,
            isDirect = room.isDirect,
            callerId = senderId,
            callerName = sender.displayName ?: room.displayName.takeIf { room.isDirect } ?: senderId,
            callerAvatarUrl = sender.avatarUrl ?: room.avatarUrl,
            network = result.network,
            phase = result.phase,
            isVideo = result.isVideo,
            timestampMillis = timestamp,
            phoneNumber = result.phoneNumber,
            expiresAtMillis = expiresAt,
        )
    }

    /**
     * Reads Beeper's `com.beeper.action_message` from event content. In an
     * encrypted room the raw notification event may be the ciphertext, in which
     * case this returns null and the parser falls back to matching the body.
     */
    internal fun actionMessageOf(content: JSONObject?): Pair<String?, String?>? =
        content?.optJSONObject(ACTION_MESSAGE_KEY)
            ?.let { it.optString("type").ifEmpty { null } to it.optString("call_type").ifEmpty { null } }
}
