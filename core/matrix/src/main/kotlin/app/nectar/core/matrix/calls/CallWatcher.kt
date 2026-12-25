package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.customNameOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.CallDeclineListener
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.NotificationItem
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.RoomMessageLikeEvent
import org.matrix.rustcomponents.sdk.RoomMessageLikeEventsListener
import org.matrix.rustcomponents.sdk.SyncNotificationListener
import org.matrix.rustcomponents.sdk.TaskHandle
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
 * This only runs while Nectar is syncing. When the app is stopped, push
 * (app.nectar.push) fetches the event and rings through the same
 * [NotificationCalls.signalOf].
 */
class CallWatcher internal constructor(private val ownUserId: String) {

    // A channel, not a SharedFlow: a ring that arrives before the app starts
    // collecting must wait for it rather than vanish.
    private val channel = Channel<CallSignal>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Calls as they happen. Meant for a single collector (the call notifier). */
    val signals: Flow<CallSignal> = channel.receiveAsFlow().map { signal ->
        signal.copy(customName = client?.customNameOf(signal.callerId))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var client: Client? = null
    @Volatile private var closed = false

    /** Rooms being watched for the end of a ringing call. */
    private val endWatches = mutableMapOf<String, Pair<List<TaskHandle>, Job>>()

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
                    NotificationCalls.signalOf(notification, roomId, ownUserId)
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
            endWatches.values.forEach { (handles, job) ->
                handles.forEach { it.cancel() }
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
            CallPhase.Ringing -> if (signal.network == CallNetwork.Matrix) watchMatrixCall(signal) else watchForEnd(signal)
            CallPhase.Ended, CallPhase.HandledElsewhere, CallPhase.Missed -> stopWatching(signal.roomId)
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
        keepWatching(ring.roomId, listOf(handle))
    }

    /** Follows a Matrix call that's ringing: the caller may give up, or another of your devices may take it. */
    private fun watchMatrixCall(ring: CallSignal) {
        val room = runCatching { client?.getRoom(ring.roomId) }.getOrNull() ?: return
        stopWatching(ring.roomId)
        fun finish(phase: CallPhase) {
            if (!closed) emit(ring.copy(eventId = "${ring.eventId}/$phase", phase = phase, timestampMillis = System.currentTimeMillis()))
        }
        val handles = mutableListOf<TaskHandle>()
        try {
            handles += room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
                // The ring can arrive before the caller's own "I'm in the call", or after.
                @Volatile private var started = runCatching { room.hasActiveRoomCall() }.getOrDefault(false)
                override fun call(roomInfo: RoomInfo) {
                    val call = roomInfo.roomCall()
                    when {
                        ownUserId in call.participants -> finish(CallPhase.HandledElsewhere)
                        call.active -> started = true
                        started -> finish(CallPhase.Ended)
                    }
                }
            })
            handles += room.subscribeToCallDeclineEvents(ring.eventId, object : CallDeclineListener {
                override fun call(declinerUserId: String) {
                    if (declinerUserId == ownUserId) finish(CallPhase.HandledElsewhere)
                }
            })
        } catch (_: Exception) {
            // Then it rings until it times out.
        }
        keepWatching(ring.roomId, handles)
    }

    private fun keepWatching(roomId: String, handles: List<TaskHandle>) {
        // Nothing rings longer than this; don't hold the subscriptions forever.
        val timeout = scope.launch {
            delay(END_WATCH_MS)
            stopWatching(roomId)
        }
        synchronized(endWatches) { endWatches[roomId] = handles to timeout }
    }

    private fun stopWatching(roomId: String) {
        synchronized(endWatches) { endWatches.remove(roomId) }?.let { (handles, job) ->
            handles.forEach { it.cancel() }
            job.cancel()
        }
    }

    private fun parseRaw(senderId: String, contentJson: String, timestamp: Long): CallNoticeParser.Result? {
        val content = JSONObject(contentJson)
        val action = NotificationCalls.actionMessageOf(content)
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

    private companion object {
        const val END_WATCH_MS = 2 * 60 * 1000L
    }
}
