package app.nectar.core.matrix.calls

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.customNameOf
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.rooms.RoomSummary
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientProperties
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.WidgetCapabilities
import org.matrix.rustcomponents.sdk.WidgetCapabilitiesProvider
import org.matrix.rustcomponents.sdk.WidgetDriverAndHandle
import org.matrix.rustcomponents.sdk.WidgetEventFilter
import org.matrix.rustcomponents.sdk.generateWebviewUrl
import org.matrix.rustcomponents.sdk.getElementCallRequiredPermissions
import org.matrix.rustcomponents.sdk.makeWidgetDriver
import org.matrix.rustcomponents.sdk.newVirtualElementCallWidget
import uniffi.matrix_sdk.EncryptionSystem
import uniffi.matrix_sdk.Intent
import uniffi.matrix_sdk.VirtualElementCallWidgetConfig
import uniffi.matrix_sdk.VirtualElementCallWidgetProperties
import uniffi.matrix_sdk_base.EncryptionState
import uniffi.ruma_events.StateEventType

/** Whether a call in a chat would work, checked before the call page opens. */
enum class CallReadiness {
    Ready,

    /** The homeserver advertises no calling (LiveKit) backend. */
    NotSetUp,

    /** The chat lives on a bridge, which can't carry calls. */
    Bridged,

    /** The chat's rules keep members out of calls, and you can change that ([MatrixCalls.allowCalls]). */
    CanAllow,

    /** The chat's rules keep you out of calls; an admin has to change them. */
    NotAllowed,
}

/** The call going on in a room right now, if any. */
data class RoomCall(
    /** Matrix ids of whoever is in it; one entry per device. Empty when there's no call. */
    val participants: List<String>,
) {
    val active: Boolean get() = participants.isNotEmpty()

    companion object {
        val None = RoomCall(emptyList())
    }
}

/**
 * Voice and video calls between Matrix users (MatrixRTC over the homeserver's
 * LiveKit server), compatible with Element X and Element Web. The call itself
 * runs in the bundled Element Call page (see [CallPage]); this opens one and
 * connects it to the account.
 *
 * Only for plain Matrix chats: bridges can't carry call audio.
 */
class MatrixCalls internal constructor(
    private val client: Client,
    private val rooms: RoomListRepository,
    private val ownUserId: String,
) {

    private val bridges = BridgeLookup(client)

    /**
     * Whether calling in [roomId] would work. Throws when it can't tell
     * because the server can't be reached.
     */
    suspend fun readiness(roomId: String): CallReadiness {
        // The chat list guesses networks from member ids; the bridge's own mark on the room is certain.
        if (bridges.roomBridge(roomId) is BridgeLookup.Lookup.Found) return CallReadiness.Bridged
        if (!client.isLivekitRtcSupported()) return CallReadiness.NotSetUp
        return permission(roomId)
    }

    /** Follows whether a call is going on in [roomId]. */
    fun callIn(roomId: String): Flow<RoomCall> = callbackFlow {
        val room = rooms.room(roomId)
        val handle = room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
            override fun call(roomInfo: RoomInfo) {
                trySend(roomInfo.roomCall())
            }
        })
        trySend(room.roomInfo().roomCall())
        awaitClose {
            handle.cancel()
            room.destroy()
        }
    }.distinctUntilChanged()

    /**
     * Joining a call means writing a state event, which default room rules
     * reserve for moderators. Rooms made for calling (Element's, and now
     * Nectar's) open that up; older groups may not have.
     */
    private suspend fun permission(roomId: String): CallReadiness = rooms.room(roomId).use { room ->
        room.getPowerLevels().use { levels ->
            val canChange = levels.canOwnUserSendState(StateEventType.RoomPowerLevels)
            val everyoneCan = (levels.eventLevel() ?: levels.values().stateDefault) <= levels.values().usersDefault
            when {
                // An admin could call, but nobody else could answer.
                canChange && !everyoneCan && !isOneToOne(room.roomInfo()) -> CallReadiness.CanAllow
                levels.canOwnUserSendState(StateEventType.CallMember) -> CallReadiness.Ready
                canChange -> CallReadiness.CanAllow
                else -> CallReadiness.NotAllowed
            }
        }
    }

    /** Lets every member of [roomId] join calls. Changes nothing else about the room's rules. */
    suspend fun allowCalls(roomId: String) {
        rooms.room(roomId).use { room ->
            val current = RoomStateRequest(client).content(roomId, POWER_LEVELS)
            room.sendStateEventRaw(POWER_LEVELS, "", CallPowerLevels.allowCalls(current))
        }
    }

    /**
     * Prepares to start or join the call in [roomId]. Nothing happens on
     * Matrix until the page at [MatrixCallSession.url] is loaded and
     * [MatrixCallSession.run] is running.
     *
     * @param pageUrl where the platform serves Element Call's index.html
     * @param dark match the app's theme
     * @param languageTag e.g. `en-AU`
     */
    suspend fun open(roomId: String, video: Boolean, pageUrl: String, dark: Boolean, languageTag: String?): MatrixCallSession {
        val room = rooms.room(roomId)
        try {
            // Not every room's state is loaded; the encryption choice must be right.
            val encrypted = room.latestEncryptionState() == EncryptionState.ENCRYPTED
            val info = room.roomInfo()
            val intent = callIntent(oneToOne = isOneToOne(info), ongoing = room.hasActiveRoomCall(), video = video)
            val widgetId = UUID.randomUUID().toString()
            val settings = newVirtualElementCallWidget(
                VirtualElementCallWidgetProperties(
                    elementCallUrl = pageUrl,
                    widgetId = widgetId,
                    encryption = if (encrypted) EncryptionSystem.PerParticipantKeys else EncryptionSystem.Unencrypted,
                ),
                // Everything else follows from the intent, as Element Call sees fit.
                VirtualElementCallWidgetConfig(intent = intent),
            )
            val url = generateWebviewUrl(
                settings,
                room,
                ClientProperties(clientId = "app.nectar", languageTag = languageTag, theme = if (dark) "dark" else "light"),
            )
            val capabilities = getElementCallRequiredPermissions(ownUserId, client.deviceId())
            return MatrixCallSession(
                roomId = roomId,
                roomName = info.displayName ?: roomId,
                isVideo = video,
                url = if (isOneToOne(info) || video) url else voiceUrl(url),
                widgetId = widgetId,
                room = room,
                driver = makeWidgetDriver(settings),
                capabilities = capabilities.withScreenSharing(),
                me = CallDevice(ownUserId, client.deviceId()),
                encrypted = encrypted,
                customName = { client.customNameOf(it) },
            )
        } catch (t: Throwable) {
            room.destroy()
            throw t
        }
    }

    /** Tells the caller you won't answer, and stops your other devices ringing. */
    suspend fun decline(ring: CallSignal) {
        rooms.room(ring.roomId).use { it.declineCall(ring.eventId) }
    }

    private fun org.matrix.rustcomponents.sdk.RoomPowerLevels.eventLevel(): Long? =
        events().entries.firstOrNull { (type, _) ->
            (type as? org.matrix.rustcomponents.sdk.FfiTimelineEventType.State)?.value == StateEventType.CallMember
        }?.value

    companion object {
        /**
         * The room to call in for a chat list row: its Matrix chat, if there's
         * one. Null when it only has bridged chats.
         */
        fun roomFor(item: ChatListItem, ownUserId: String): RoomSummary? = item.rooms.firstOrNull { room ->
            !room.isInvite && (item.network(room.roomId) ?: Network.forRoom(room, ownUserId) ?: Network.Matrix) == Network.Matrix
        }

        private const val POWER_LEVELS = "m.room.power_levels"

        internal fun isOneToOne(info: RoomInfo): Boolean =
            info.isDirect && info.activeMembersCount - minOf(info.activeServiceMembersCount, info.activeMembersCount) <= 2uL

        internal fun callIntent(oneToOne: Boolean, ongoing: Boolean, video: Boolean): Intent = when {
            !oneToOne -> if (ongoing) Intent.JOIN_EXISTING else Intent.START_CALL
            ongoing -> if (video) Intent.JOIN_EXISTING_DM else Intent.JOIN_EXISTING_DM_VOICE
            else -> if (video) Intent.START_CALL_DM else Intent.START_CALL_DM_VOICE
        }

        /**
         * Element Call has voice intents for groups, but the SDK can't say
         * them yet. Without this a group voice call would open with the camera on.
         */
        internal fun voiceUrl(url: String): String =
            url.replace(Regex("""([?&]intent=(?:start_call|join_existing))(?=&|$)"""), "$1_voice")
    }
}

/** Lets the call carry Nectar's own private messages about a shared screen, next to Element Call's. */
private fun WidgetCapabilities.withScreenSharing(): WidgetCapabilities {
    val ours = WidgetEventFilter.ToDevice(ScreenSharing.EVENT)
    return copy(read = read + ours, send = send + ours)
}

internal fun RoomInfo.roomCall(): RoomCall =
    if (hasRoomCall) RoomCall(activeRoomCallParticipants) else RoomCall.None

/** One open call page and its line to the account. Call [close] when the page is gone. */
class MatrixCallSession internal constructor(
    val roomId: String,
    val roomName: String,
    val isVideo: Boolean,
    /** The page to load, with everything Element Call needs in the fragment. */
    val url: String,
    private val widgetId: String,
    private val room: Room,
    private val driver: WidgetDriverAndHandle,
    private val capabilities: WidgetCapabilities,
    me: CallDevice,
    encrypted: Boolean,
    /** The name you gave someone, if you did. */
    private val customName: suspend (userId: String) -> String?,
) : AutoCloseable {

    enum class Event {
        /** You're in the call. */
        Joined,

        /** You left the call, by either end's doing. */
        HungUp,

        /** The page is finished and should be closed. */
        Close,
    }

    private val outgoing = Channel<String>(Channel.UNLIMITED)
    private val notices = Channel<Event>(Channel.UNLIMITED)
    private val hangUpId = "nectar-${UUID.randomUUID()}"
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    private val privately = Channel<Pair<CallDevice, JSONObject>>(Channel.UNLIMITED)
    private val namesWanted = Channel<String>(Channel.UNLIMITED)
    @Volatile private var privateReply: CompletableDeferred<Unit>? = null

    /** Drawing on shared screens and controlling them. */
    val sharing = ScreenSharing(
        me,
        encrypted,
        object : ScreenSharing.Line {
            override fun toDevice(to: CallDevice, content: JSONObject) {
                privately.trySend(to to content)
            }

            override fun toPage(message: JSONObject) {
                outgoing.trySend(message.toString())
            }

            override fun isInCall(userId: String): Boolean =
                !closed.get() && runCatching { userId in room.activeRoomCallParticipants() }.getOrDefault(false)

            override fun lookUpName(userId: String) {
                namesWanted.trySend(userId)
            }
        },
    )

    /** Messages to hand to the page, in order. For one collector. */
    val toPage: Flow<String> = outgoing.receiveAsFlow()

    /** For one collector. */
    val events: Flow<Event> = notices.receiveAsFlow()

    /** Connects the page to Matrix. Suspends for as long as the call page lives. */
    suspend fun run() = coroutineScope {
        val receiving = launch {
            while (true) {
                val message = driver.handle.recv() ?: break
                if (!takePrivateMessage(message)) outgoing.trySend(message)
            }
        }
        val extras = launch {
            launch { privately.consumeEach { (to, content) -> sendPrivately(to, content) } }
            launch { namesWanted.consumeEach { lookUpName(it) } }
            while (true) {
                delay(1_000)
                sharing.tick()
            }
        }
        driver.driver.run(
            room,
            object : WidgetCapabilitiesProvider {
                // Exactly what Element Call needs, whatever it asked for.
                override suspend fun acquireCapabilities(capabilities: WidgetCapabilities) = this@MatrixCallSession.capabilities
            },
        )
        receiving.cancel()
        extras.cancel()
    }

    /** Private messages go one at a time, so they arrive in order. */
    private suspend fun sendPrivately(to: CallDevice, content: JSONObject) {
        val sent = CompletableDeferred<Unit>()
        privateReply = sent
        driver.handle.send(WidgetMessages.sendToDevice(widgetId, PRIVATE_ID, ScreenSharing.EVENT, to, content))
        withTimeoutOrNull(PRIVATE_WAIT_MS) { sent.await() }
    }

    /** Takes what the SDK says about our own private messages, which the page knows nothing of. */
    private fun takePrivateMessage(message: String): Boolean {
        if (WidgetMessages.isReplyTo(message, PRIVATE_ID)) {
            privateReply?.complete(Unit)
            return true
        }
        val received = WidgetMessages.privateMessage(message, ScreenSharing.EVENT) ?: return false
        driver.handle.send(WidgetMessages.acknowledge(message))
        sharing.onToDevice(received.sender, received.content)
        return true
    }

    private suspend fun lookUpName(userId: String) {
        val name = try {
            customName(userId) ?: room.member(userId).displayName
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // Their Matrix id will do.
        }
        if (!name.isNullOrBlank()) sharing.named(userId, name)
    }

    /** Takes a message from the page. */
    fun fromPage(message: String) {
        if (closed.get() || WidgetMessages.isReplyTo(message, hangUpId)) return
        WidgetMessages.ownMessage(message)?.let { return sharing.onPage(it) }
        val notice = WidgetMessages.noticeOf(message)
        if (notice == null) {
            driver.handle.send(message)
            return
        }
        outgoing.trySend(WidgetMessages.acknowledge(message))
        when (notice) {
            WidgetMessages.Notice.Joined -> notices.trySend(Event.Joined)
            WidgetMessages.Notice.HungUp -> notices.trySend(Event.HungUp)
            WidgetMessages.Notice.Close -> notices.trySend(Event.Close)
            WidgetMessages.Notice.Other -> Unit
        }
    }

    /**
     * Leaves the call properly, so others see you go at once instead of after
     * a timeout. The page answers with [Event.Close]; don't wait for it forever.
     */
    fun hangUp() {
        outgoing.trySend(WidgetMessages.hangUp(widgetId, hangUpId))
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        sharing.close()
        outgoing.close()
        notices.close()
        driver.destroy()
        room.destroy()
    }

    private companion object {
        const val PRIVATE_ID = "nectar-private"
        const val PRIVATE_WAIT_MS = 10_000L
    }
}

/** Room rules (`m.room.power_levels`) for calling. */
internal object CallPowerLevels {
    /** Unstable names of "I'm in the call" and its successor, as clients send them today. */
    val EVENTS = listOf("org.matrix.msc3401.call.member", "m.call.member")

    /**
     * For new groups. A server replaces its whole default `events` map with
     * this, so it repeats Synapse's defaults rather than losing them.
     */
    val NEW_ROOM_EVENTS: Map<String, Int> = mapOf(
        "m.room.name" to 50,
        "m.room.avatar" to 50,
        "m.room.canonical_alias" to 50,
        "m.room.power_levels" to 100,
        "m.room.history_visibility" to 100,
        "m.room.tombstone" to 100,
        "m.room.server_acl" to 100,
        "m.room.encryption" to 100,
    ) + EVENTS.associateWith { 0 }

    fun allowCalls(content: String): String {
        val json = JSONObject(content)
        val events = json.optJSONObject("events") ?: JSONObject().also { json.put("events", it) }
        val everyone = json.optInt("users_default", 0)
        EVENTS.forEach { events.put(it, everyone) }
        return json.toString()
    }
}
