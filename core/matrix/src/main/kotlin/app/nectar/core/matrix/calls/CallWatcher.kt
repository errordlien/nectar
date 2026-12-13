package app.nectar.core.matrix.calls

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.MessageLikeEventContent
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.NotificationEvent
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.RoomMessageLikeEvent
import org.matrix.rustcomponents.sdk.RoomMessageLikeEventsListener
import org.matrix.rustcomponents.sdk.RtcCallIntent
import org.matrix.rustcomponents.sdk.RtcNotificationType
import org.matrix.rustcomponents.sdk.SyncNotificationListener
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TimelineEventContent
import uniffi.ruma_events.MessageLikeEventType

/**
 * Watches sync for call activity and turns it into [CallSignal]s.
 *
 * Rings are found through the SDK's sync notification handler, which fires for
 * every event the user's push rules say should notify. So a muted room won't
 * ring, and Nectar doesn't have to subscribe to every room's timeline.
 *
 * Once a room is ringing, that one room is watched directly for the bridge's
 * "Call ended" / missed-call notice, because those are often `m.notice` and the
 * default push rules suppress notices.
 *
 * This only runs while Nectar is syncing. Until push (UnifiedPush) lands, a
 * call that arrives while the app is fully stopped won't ring.
 */
class CallWatcher internal constructor(private val ownUserId: String) {

    // A channel, not a SharedFlow: a ring that arrives before the app starts
    // collecting must wait for it rather than vanish.
    private val channel = Channel<CallSignal>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Calls as they happen. Meant for a single collector (the call notifier). */
    val signals: Flow<CallSignal> = channel.receiveAsFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var client: Client? = null
    @Volatile private var closed = false

    /** Rooms being watched for the end of a ringing call. */
    private val endWatches = mutableMapOf<String, Pair<TaskHandle, Job>>()

    /** Event ids already reported, so one event never produces two signals. */
    private val seen = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>) = size > 200
    }

    internal suspend fun attach(client: Client) {
        this.client = client
        client.registerNotificationHandler(object : SyncNotificationListener {
            override fun onNotification(notification: NotificationItem, roomId: String) {
                if (closed) return
                val signal = try {
                    toSignal(notification, roomId)
                } catch (_: Exception) {
                    // A malformed event must never break sync callbacks.
                    null
                }
                signal?.let(::emit)
            }
        })
    }

    internal fun close() {
        closed = true
        synchronized(endWatches) {
            endWatches.values.forEach { (handle, job) ->
                handle.cancel()
                job.cancel()
            }
            endWatches.clear()
        }
        scope.cancel()
        channel.close()
        client = null
    }

    private fun emit(signal: CallSignal) {
        synchronized(seen) {
            if (seen.put(signal.eventId, Unit) != null) return
        }
        channel.trySend(signal)
        when (signal.phase) {
            CallPhase.Ringing -> if (signal.network != CallNetwork.Matrix) watchForEnd(signal)
            CallPhase.Ended, CallPhase.Missed -> stopWatching(signal.roomId)
        }
    }

    private fun watchForEnd(ring: CallSignal) {
        val room = runCatching { client?.getRoom(ring.roomId) }.getOrNull() ?: return
        stopWatching(ring.roomId)
        val handle = try {
            room.subscribeToMessageLikeEvents(
                MessageLikeEventType.RoomMessage,
                object : RoomMessageLikeEventsListener {
                    override fun onEvent(event: RoomMessageLikeEvent) {
                        if (closed || event.sender != ring.callerId) return
                        val ended = try {
                            parseRaw(event.sender, event.contentJson, event.timestamp.toLong())
                        } catch (_: Exception) {
                            null
                        } ?: return
                        if (ended.phase == CallPhase.Ringing) return
                        emit(
                            ring.copy(
                                eventId = event.eventId,
                                phase = ended.phase,
                                timestampMillis = event.timestamp.toLong(),
                            ),
                        )
                    }
                },
            )
        } catch (_: Exception) {
            return
        }
        // Bridges stop ringing well within this; don't hold the subscription forever.
        val timeout = scope.launch {
            delay(END_WATCH_MS)
            stopWatching(ring.roomId)
        }
        synchronized(endWatches) { endWatches[ring.roomId] = handle to timeout }
    }

    private fun stopWatching(roomId: String) {
        synchronized(endWatches) { endWatches.remove(roomId) }?.let { (handle, job) ->
            handle.cancel()
            job.cancel()
        }
    }

    private fun toSignal(item: NotificationItem, roomId: String): CallSignal? {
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

    private fun parseRaw(senderId: String, contentJson: String, timestamp: Long): CallNoticeParser.Result? {
        val content = JSONObject(contentJson)
        val action = actionMessageOf(content)
        return CallNoticeParser.parse(
            CallNoticeParser.Input(
                senderId = senderId,
                msgtype = content.optString("msgtype").ifEmpty { null },
                body = content.optString("body").ifEmpty { null },
                actionType = action?.first,
                callType = action?.second,
                timestampMillis = timestamp,
            ),
            ownUserId = ownUserId,
            nowMillis = System.currentTimeMillis(),
            followUp = true,
        )
    }

    /**
     * Reads Beeper's `com.beeper.action_message` from event content. In an
     * encrypted room the raw notification event may be the ciphertext, in which
     * case this returns null and the parser falls back to matching the body.
     */
    private fun actionMessageOf(content: JSONObject?): Pair<String?, String?>? =
        content?.optJSONObject(ACTION_MESSAGE_KEY)
            ?.let { it.optString("type").ifEmpty { null } to it.optString("call_type").ifEmpty { null } }

    private companion object {
        const val ACTION_MESSAGE_KEY = "com.beeper.action_message"
        const val END_WATCH_MS = 2 * 60 * 1000L
    }
}
