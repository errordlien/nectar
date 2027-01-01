package app.nectar.core.matrix

import app.nectar.core.matrix.account.Account
import app.nectar.core.matrix.calls.CallPowerLevels
import app.nectar.core.matrix.calls.CallWatcher
import app.nectar.core.matrix.calls.MatrixCalls
import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.ContactDirectory
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.media.MediaLoader
import app.nectar.core.matrix.pins.PinStore
import app.nectar.core.matrix.profiles.BridgeSpaces
import app.nectar.core.matrix.profiles.Profile
import app.nectar.core.matrix.profiles.Profiles
import app.nectar.core.matrix.rooms.RoomController
import app.nectar.core.matrix.rooms.RoomListRepository
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.scheduling.MessageScheduler
import app.nectar.core.matrix.scheduling.ScheduledMessage
import app.nectar.core.matrix.search.ChatSearch
import app.nectar.core.matrix.search.MessageSearch
import app.nectar.core.matrix.search.SearchIndexFiles
import app.nectar.core.matrix.honeycomb.Honeycomb
import app.nectar.core.matrix.honeycomb.LeftoverChats
import app.nectar.core.matrix.security.SecurityManager
import app.nectar.core.matrix.settings.AccountDataSettings
import app.nectar.core.matrix.settings.ServerAccountData
import app.nectar.core.matrix.settings.SettingsStore
import app.nectar.core.matrix.spaces.Spaces
import app.nectar.core.matrix.swarm.AccountSwarmSource
import app.nectar.core.matrix.swarm.SwarmFiles
import app.nectar.core.matrix.swarm.SwarmLibrary
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.ThreadList
import java.io.File
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.DateDividerMode
import org.matrix.rustcomponents.sdk.PowerLevels
import org.matrix.rustcomponents.sdk.TimelineConfiguration
import org.matrix.rustcomponents.sdk.TimelineFilter
import org.matrix.rustcomponents.sdk.TimelineFocus
import uniffi.matrix_sdk_ui.TimelineEventFocusThreadMode
import uniffi.matrix_sdk_ui.TimelineReadReceiptTracking
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.SendQueueRoomErrorListener
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.TaskHandle
import uniffi.matrix_sdk_base.EncryptionState

/**
 * Everything the signed-in UI needs from one account: the chat list, opening
 * conversations, and media. Built once sync has been set up, closed on logout.
 *
 * This is the seam the UI depends on, so the FFI types stay in :core:matrix.
 */
class MatrixSession private constructor(
    private val client: Client,
    val rooms: RoomListRepository,
    /** This account's profiles, and which chats each shows. [rooms], [contacts] and [search] follow the active one. */
    val profiles: Profiles,
    private val scope: CoroutineScope,
    /** Send-later queue for this account. */
    val scheduler: MessageScheduler,
    searchIndexFiles: SearchIndexFiles?,
    /** Whether messages and keys are encrypted on this device; see [StoredSession.storeKey]. */
    val storageEncrypted: Boolean,
    /** Device verification, recovery key and key storage: what makes encrypted messages decrypt. */
    val security: SecurityManager,
    swarmFiles: SwarmFiles?,
) : AutoCloseable {

    val userId: String = client.userId()
    val media = MediaLoader(client)

    /** People merged across bridges, plus merge suggestions. */
    val contacts = ContactDirectory(client, rooms, userId, profiles.view)

    /** Incoming calls: bridged call notices to redirect, and Matrix rings to answer. */
    val calls = CallWatcher(userId)

    /** Places and joins calls in Matrix chats. */
    val matrixCalls = MatrixCalls(client, rooms, userId)

    /** Finds messages by what they say, in every chat. */
    val search = MessageSearch(client, userId, searchIndexFiles, shows = { profiles.view.value.shows(it) })

    /** Your own profile, blocked users, and the user directory. */
    val account = Account(client)

    /** Honeycomb's API, on servers that run it: bridge logins from inside Nectar. */
    val honeycomb = Honeycomb(client, userId)

    /** App settings kept in this account, for the person's other devices and Hive apps. */
    val settings: SettingsStore = AccountDataSettings(client)

    /** What Swarm keeps on Honeycomb, for search. */
    val swarm = SwarmLibrary(AccountSwarmSource(userId, honeycomb, ServerAccountData(client)), swarmFiles)

    private val bridges = BridgeLookup(client)

    /** Groups of chats, kept in Matrix. */
    val spaces = Spaces(client, profiles, bridges, scope)

    /** Finds and removes what accounts you've signed out of left behind. */
    val leftovers = LeftoverChats(client, honeycomb, bridges, rooms, scope)

    private val pins = PinStore(client::accountData, client::setAccountData, scope)
    private var sendQueueHandle: TaskHandle? = null
    private val pendingReenables = ConcurrentHashMap<String, Job>()

    // Closed with the session so no timeline outlives a logout.
    private val conversations = Collections.newSetFromMap(ConcurrentHashMap<ConversationTimeline, Boolean>())

    /**
     * Opens the live timeline for [roomId], or with [aroundEventId] the part of
     * its history around that message (needs the server). The caller must close it.
     */
    suspend fun openConversation(roomId: String, aroundEventId: String? = null): ConversationTimeline = openTimeline(
        roomId,
        if (aroundEventId == null) {
            TimelineFocus.Live(hideThreadedEvents = false)
        } else {
            TimelineFocus.Event(
                eventId = aroundEventId,
                numContextEvents = CONTEXT_EVENTS,
                threadMode = TimelineEventFocusThreadMode.Automatic(hideThreadedEvents = false),
            )
        },
        // Track receipts on messages so bubbles can show who has read them.
        TimelineReadReceiptTracking.MESSAGE_LIKE_EVENTS,
    )

    /**
     * Opens the thread under [rootEventId] in [roomId]. Everything sent there
     * goes into the thread. The caller must close it.
     */
    suspend fun openThread(roomId: String, rootEventId: String): ConversationTimeline =
        openTimeline(roomId, TimelineFocus.Thread(rootEventId), TimelineReadReceiptTracking.MESSAGE_LIKE_EVENTS)

    /** Lists the threads in a chat, which is [chatRooms] as for [chatSearch]. The caller must close it. */
    fun threads(chatRooms: List<Pair<String, Network?>>): ThreadList = ThreadList(chatRooms.map { (id, network) -> ThreadList.Source(id, network, rooms.room(id)) }, userId)

    /**
     * Searches one chat's messages and media. [chatRooms] is every room it
     * shows (several for a linked contact) with its network, the opened one
     * first. The caller must close it.
     */
    fun chatSearch(chatRooms: List<Pair<String, Network?>>): ChatSearch = ChatSearch(
        rooms = chatRooms,
        openLive = { openTimeline(it, TimelineFocus.Live(hideThreadedEvents = false), TimelineReadReceiptTracking.DISABLED) },
        openPinned = { openTimeline(it, TimelineFocus.PinnedEvents, TimelineReadReceiptTracking.DISABLED) },
        messages = MessageSearch(client, userId, files = null, onlyIn = chatRooms.mapTo(LinkedHashSet()) { it.first }),
        indexing = search.state,
    )

    private suspend fun openTimeline(roomId: String, focus: TimelineFocus, receipts: TimelineReadReceiptTracking): ConversationTimeline {
        rooms.subscribe(listOf(roomId))
        val room = rooms.room(roomId)
        val timeline = room.timelineWithConfiguration(
            TimelineConfiguration(
                focus = focus,
                filter = TimelineFilter.All,
                internalIdPrefix = null,
                dateDividerMode = DateDividerMode.DAILY,
                trackReadReceipts = receipts,
                // Only feeds a UTD analytics hook (Element X's Sentry/PostHog). Nectar has
                // none, and the SDK refuses to build the timeline without one. The reason
                // shown in the UI comes from each event's own UtdCause, so it still works.
                reportUtds = false,
            ),
        )
        val conversation = ConversationTimeline(room, timeline, userId, isLive = focus is TimelineFocus.Live || focus is TimelineFocus.Thread, (focus as? TimelineFocus.Thread)?.rootEventId, pins.room(roomId), bridges) { conversations.remove(it) }
        conversations += conversation
        try {
            conversation.start()
        } catch (t: Throwable) {
            // Includes cancellation: nobody else holds a reference to close it.
            conversation.close()
            throw t
        }
        return conversation
    }

    /** Details, members and settings of [roomId]. The caller must close it. */
    suspend fun roomController(roomId: String): RoomController {
        val controller = RoomController(client, rooms.room(roomId))
        controller.start()
        return controller
    }

    /**
     * Opens (or creates) a direct chat with [userId] and returns its room id.
     * New DMs are end-to-end encrypted.
     */
    suspend fun startDirectChat(userId: String): String {
        client.getDmRoom(userId)?.let { existing -> return existing.id().also { existing.destroy() } }
        val roomId = client.createRoom(
            CreateRoomParameters(
                name = null,
                isEncrypted = true,
                isDirect = true,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.TRUSTED_PRIVATE_CHAT,
                invite = listOf(userId),
            ),
        )
        runCatching { client.awaitRoomRemoteEcho(roomId).destroy() }
        return roomId
    }

    /** Creates a group chat and returns its room id. */
    suspend fun createGroup(name: String, topic: String?, invite: List<String>, encrypted: Boolean, public: Boolean = false): String {
        val roomId = client.createRoom(
            CreateRoomParameters(
                name = name.trim().ifEmpty { null },
                topic = topic?.trim()?.ifEmpty { null },
                isEncrypted = encrypted && !public,
                isDirect = false,
                visibility = if (public) RoomVisibility.Public else RoomVisibility.Private,
                preset = if (public) RoomPreset.PUBLIC_CHAT else RoomPreset.PRIVATE_CHAT,
                invite = invite.ifEmpty { null },
                // By default only moderators could join a call.
                powerLevelContentOverride = PowerLevels(
                    usersDefault = null,
                    eventsDefault = null,
                    stateDefault = null,
                    ban = null,
                    kick = null,
                    redact = null,
                    invite = null,
                    notifications = null,
                    users = emptyMap(),
                    events = CallPowerLevels.NEW_ROOM_EVENTS,
                ),
            ),
        )
        runCatching { client.awaitRoomRemoteEcho(roomId).destroy() }
        return roomId
    }

    /** Joins a room by `!id` or `#alias:server` and returns its id. */
    suspend fun joinRoom(idOrAlias: String): String {
        val room = client.joinRoomByIdOrAlias(idOrAlias.trim(), emptyList())
        return room.id().also { room.destroy() }
    }

    /** Whether this account is in [roomId], or invited to it. */
    fun hasRoom(roomId: String): Boolean = runCatching { client.getRoom(roomId)?.use { true } }.getOrNull() == true

    /** Messages waiting to be sent in the chats the active profile shows. */
    val scheduled: Flow<List<ScheduledMessage>> = combine(scheduler.messages, profiles.view) { waiting, view ->
        if (!view.hidesAnything) return@combine waiting
        val shown = rooms.summaries(waiting.map { it.roomId }.distinct()).filter(view::shows).mapTo(HashSet()) { it.roomId }
        waiting.filter { it.roomId in shown }
    }

    /** Puts one of the profiles on screen on this device. */
    fun selectProfile(profileId: String) {
        search.setQuery("")
        profiles.select(profileId)
    }

    /** The profiles that show [roomId]; every one if that can't be told. */
    suspend fun profilesFor(roomId: String): List<Profile> {
        val view = profiles.view.value
        val room = rooms.summaries(listOf(roomId)).firstOrNull() ?: return view.set.profiles
        return view.profilesFor(room)
    }

    /** Whether [roomId] is end-to-end encrypted. True as well when that can't be told. */
    suspend fun isEncrypted(roomId: String): Boolean = try {
        rooms.room(roomId).use { it.latestEncryptionState() } != EncryptionState.NOT_ENCRYPTED
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true
    }

    /**
     * Raw `/preview_url` JSON (OpenGraph keys like `og:title`) for [url], or
     * null if the server has none. Callers should cache.
     */
    suspend fun urlPreview(url: String): String? = client.getUrlPreview(url, null)

    /**
     * When sending fails (usually the network), the SDK disables that room's
     * send queue and leaves messages parked. Re-enable it after a pause so
     * they go out by themselves once we're back online; if it fails again the
     * SDK reports again and we wait again.
     */
    private fun watchSendQueues() {
        sendQueueHandle = client.subscribeToSendQueueStatus(object : SendQueueRoomErrorListener {
            override fun onError(roomId: String, error: ClientException) {
                pendingReenables[roomId]?.cancel()
                pendingReenables[roomId] = scope.launch {
                    delay(SEND_QUEUE_RETRY_DELAY_MS)
                    try {
                        rooms.room(roomId).enableSendQueue(true)
                    } catch (_: Exception) {
                        // Room gone (left/forgotten): nothing to re-enable.
                    }
                    pendingReenables.remove(roomId)
                }
            }
        })
    }

    override fun close() {
        search.close()
        spaces.close()
        swarm.close()
        account.close()
        security.close()
        calls.close()
        sendQueueHandle?.cancel()
        sendQueueHandle = null
        scope.cancel()
        conversations.toList().forEach { it.close() }
        scheduler.close()
        contacts.close()
        rooms.close()
    }

    companion object {
        private val CONTEXT_EVENTS: UShort = 40u
        private const val SEND_QUEUE_RETRY_DELAY_MS = 10_000L

        /**
         * Starts syncing and everything that follows it.
         *
         * @param scheduledDir where send-later keeps its queue (one file per account)
         * @param deviceScheduler wakes the app for messages the server can't hold
         * @param searchIndexFiles where message search remembers what it has indexed
         */
        suspend fun start(
            client: Client,
            syncService: SyncService,
            scheduledDir: File,
            deviceScheduler: DeviceScheduler,
            searchIndexFiles: SearchIndexFiles?,
            storageEncrypted: Boolean,
            profilesFile: File? = null,
            swarmFiles: SwarmFiles? = null,
        ): MatrixSession {
            // Listen for verification requests before the first sync: one sent
            // while Nectar was closed arrives there, and only once.
            val security = SecurityManager(client)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val spaces = BridgeSpaces(client, BridgeLookup(client))
            val profiles = Profiles(client.userId(), client::accountData, client::setAccountData, spaces::find, profilesFile, scope)
            val rooms = RoomListRepository(syncService.roomListService(), profiles.view)
            try {
                security.verification.attach()
                syncService.start()
                rooms.start()
            } catch (t: Throwable) {
                security.close()
                rooms.close()
                scope.cancel()
                throw t
            }
            val scheduler = MessageScheduler(client, scheduledDir, deviceScheduler)
            val session = MatrixSession(client, rooms, profiles, scope, scheduler, searchIndexFiles, storageEncrypted, security, swarmFiles)
            session.watchSendQueues()
            try {
                session.security.start()
            } catch (e: CancellationException) {
                session.close()
                throw e
            } catch (_: Exception) {
                // Verification prompts won't show; messages still sync.
            }
            profiles.start(rooms.everyProfile)
            session.contacts.start()
            session.spaces.start()
            session.account.start()
            try {
                session.calls.attach(client)
            } catch (e: CancellationException) {
                session.close()
                throw e
            } catch (_: Exception) {
                // Calls just won't ring; the rest of the session still works.
            }
            return session
        }
    }
}
