package app.nectar.core.matrix.spaces

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.SpaceBridge
import app.nectar.core.matrix.profiles.Profiles
import app.nectar.core.matrix.rooms.RoomSummary
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomType
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.SpaceFilterUpdate
import org.matrix.rustcomponents.sdk.SpaceService
import org.matrix.rustcomponents.sdk.SpaceServiceSpaceFiltersListener
import org.matrix.rustcomponents.sdk.TaskHandle
import uniffi.matrix_sdk_ui.SpaceRoomListPaginationState

/** The account's spaces. [loaded] is false until the first look. */
data class SpacesState(val spaces: List<Space> = emptyList(), val loaded: Boolean = false)

/** A chat in a space that you aren't in yet. */
data class JoinableRoom(
    val roomId: String,
    val name: String,
    val avatarUrl: String?,
    val topic: String?,
    val members: Long,
    val isSpace: Boolean,
    /** Servers that can let you in. */
    internal val via: List<String>,
)

/**
 * Groups of chats, kept as Matrix spaces: `m.space.child` state in a room that
 * only holds the group. Nothing is stored by Nectar itself, so the same spaces
 * show on every device and in other Matrix apps.
 */
class Spaces internal constructor(
    private val client: Client,
    private val profiles: Profiles,
    private val lookup: BridgeLookup,
    private val scope: CoroutineScope,
) {
    /** As the server has them. */
    private val synced = MutableStateFlow(SpacesState())

    /** Chats put in or taken out that sync hasn't brought back yet. */
    private val edits = MutableStateFlow<Map<SpaceEdit, Boolean>>(emptyMap())
    private val editLock = Mutex()

    private val all: StateFlow<SpacesState> = combine(synced, edits) { state, edits -> state.copy(spaces = SpaceTree.withEdits(state.spaces, edits)) }
        .stateIn(scope, SharingStarted.Eagerly, SpacesState())

    /** The spaces the active profile shows: yours first, then the bridges'. */
    val state: StateFlow<SpacesState> = combine(all, profiles.view, profiles.knownRooms) { state, view, known ->
        if (!view.hidesAnything) state else state.copy(spaces = SpaceTree.visible(state.spaces, known, view::shows))
    }.stateIn(scope, SharingStarted.Eagerly, SpacesState())

    private val service = CompletableDeferred<SpaceService>()
    private var handle: TaskHandle? = null
    private val changed = Channel<Unit>(Channel.CONFLATED)

    /** Which bridge keeps a space, by id, for the ones that could be asked about. */
    private val bridges = ConcurrentHashMap<String, BridgeLookup.Lookup<SpaceBridge>>()

    internal fun start() {
        scope.launch {
            while (!service.isCompleted) {
                try {
                    val s = client.spaceService()
                    handle = s.subscribeToSpaceFilters(object : SpaceServiceSpaceFiltersListener {
                        override fun onUpdate(filterUpdates: List<SpaceFilterUpdate>) {
                            changed.trySend(Unit)
                        }
                    })
                    service.complete(s)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    delay(RETRY_MS)
                }
            }
            changed.trySend(Unit)
            for (ignored in changed) {
                try {
                    refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The next change looks again.
                }
            }
        }
    }

    private suspend fun refresh() {
        val spaces = service.await()
        val listed = spaces.spaceFilters().map { filter ->
            ListedSpace(
                id = filter.spaceRoom.roomId,
                name = filter.spaceRoom.displayName,
                avatarUrl = filter.spaceRoom.avatarUrl,
                isTopLevel = filter.level.toInt() == 0,
                descendants = filter.descendants,
            )
        }
        val editable = spaces.editableSpaces().mapTo(HashSet()) { it.roomId }
        val ownServer = serverName(client.userId())
        // Until the server says, go by who made it, so a bridge's spaces don't pass for yours meanwhile.
        val guesses = HashMap<String, SpaceBridge>()
        listed.filter { !bridges.containsKey(it.id) }.forEach { space ->
            val creators = runCatching { client.getRoom(space.id)?.use { it.roomInfo().creators } }.getOrNull().orEmpty()
            creators.firstNotNullOfOrNull { SpaceBridge.madeBy(it, ownServer) }?.let { guesses[space.id] = it }
        }
        fun publish() {
            val known = HashMap(guesses)
            listed.forEach { space ->
                when (val bridge = bridges[space.id]) {
                    is BridgeLookup.Lookup.Found -> known[space.id] = bridge.value
                    null -> Unit
                    else -> known -= space.id
                }
            }
            val tree = SpaceTree.sort(SpaceTree.build(listed, editable, known))
            synced.value = SpacesState(tree, loaded = true)
            edits.update { waiting -> waiting.filter { (edit, inside) -> SpaceTree.find(tree, edit.spaceId)?.let { (edit.roomId in it.roomIds) != inside } == true } }
        }
        // Asking about the bridges takes a request per space, so don't hold the list up for it.
        publish()
        val unknown = listed.filter { !bridges.containsKey(it.id) }
        if (unknown.isEmpty()) return
        var failed = false
        unknown.forEach { space ->
            val bridge = lookup.spaceBridge(space.id, ownServer)
            if (bridge == BridgeLookup.Lookup.Failed) failed = true else bridges[space.id] = bridge
        }
        publish()
        if (failed) scope.launch { delay(RETRY_MS); changed.trySend(Unit) }
    }

    /** Makes a space, inside [parentId] if given, and returns its id. Only you are in it. */
    suspend fun create(name: String, parentId: String? = null): String {
        val id = client.createRoom(
            CreateRoomParameters(
                name = name.trim(),
                // A space holds no messages, and what's in it can't be encrypted.
                isEncrypted = false,
                visibility = RoomVisibility.Private,
                preset = RoomPreset.PRIVATE_CHAT,
                isSpace = true,
            ),
        )
        bridges[id] = BridgeLookup.Lookup.None
        runCatching { client.awaitRoomRemoteEcho(id).destroy() }
        if (parentId != null) setChildren(parentId, listOf(id), inside = true)
        changed.trySend(Unit)
        return id
    }

    /**
     * Puts a chat in the space or takes it out; a linked person goes with all
     * their chats. [state] shows it at once. Throws, and undoes that, if the
     * server refuses. Finishes even if the screen that asked is closed.
     */
    suspend fun setHolds(spaceId: String, item: ChatListItem, inside: Boolean) = scope.async { change(spaceId, item, inside) }.await()

    private suspend fun change(spaceId: String, item: ChatListItem, inside: Boolean) = editLock.withLock {
        val space = SpaceTree.find(all.value.spaces, spaceId) ?: throw IllegalStateException("This space is gone")
        val rooms = (item.person?.roomIds?.toList() ?: item.rooms.map { it.roomId }).filter { (it in space.roomIds) != inside }
        val changes = rooms.associate { SpaceEdit(spaceId, it) to inside }
        edits.update { it + changes }
        try {
            setChildren(spaceId, rooms, inside)
        } catch (t: Throwable) {
            edits.update { it - changes.keys }
            throw t
        }
        // Another device may have changed it back before sync got here.
        scope.launch { delay(ECHO_MS); edits.update { it - changes.keys } }
        Unit
    }

    /**
     * Only the space says what's in it: a chat isn't told which spaces it's
     * in, because everyone in that chat could read it.
     */
    private suspend fun setChildren(spaceId: String, roomIds: List<String>, inside: Boolean) {
        // Taking one out leaves an empty event rather than a redaction, as other apps do.
        val content = if (inside) JSONObject().put("via", JSONArray(listOf(serverName(client.userId())))).toString() else "{}"
        room(spaceId).use { space -> roomIds.forEach { space.sendStateEventRaw(CHILD, it, content) } }
    }

    suspend fun rename(spaceId: String, name: String) = room(spaceId).use { it.setName(name.trim()) }

    /** Leaves the space, and takes it out of the one it's in. You stay in its chats and sub-spaces. */
    suspend fun leave(spaceId: String) {
        val parent = SpaceTree.parentOf(all.value.spaces, spaceId)
        if (parent?.canEdit == true) {
            setChildren(parent.id, listOf(spaceId), inside = false)
        }
        room(spaceId).use { it.leave() }
        changed.trySend(Unit)
    }

    /** Chats in the space that you could join. Asks the server. */
    suspend fun joinable(spaceId: String): List<JoinableRoom> = service.await().spaceRoomList(spaceId).use { list ->
        for (page in 0 until MAX_PAGES) {
            list.paginate()
            if ((list.paginationState() as? SpaceRoomListPaginationState.Idle)?.endReached == true) break
        }
        list.rooms()
            .filter { it.state != Membership.JOINED && it.state != Membership.BANNED }
            .map {
                JoinableRoom(
                    it.roomId, it.displayName, it.avatarUrl, it.topic?.takeIf(String::isNotBlank),
                    it.numJoinedMembers.toLong(), it.roomType == RoomType.Space, it.via,
                )
            }
    }

    suspend fun join(room: JoinableRoom) {
        client.joinRoomByIdOrAlias(room.roomId, room.via).destroy()
        changed.trySend(Unit)
    }

    /** Waits for [spaceId] to be listed, e.g. one just made; null if it doesn't come. */
    suspend fun awaitSpace(spaceId: String): Space? = withTimeoutOrNull(LISTED_MS) {
        state.first { SpaceTree.find(it.spaces, spaceId) != null }
    }?.let { SpaceTree.find(it.spaces, spaceId) }

    private fun room(roomId: String): Room = client.getRoom(roomId) ?: throw IllegalStateException("Nectar doesn't have this space yet")

    internal fun close() {
        handle?.cancel()
        handle = null
        changed.close()
    }

    internal companion object {
        const val CHILD = "m.space.child"
        private const val RETRY_MS = 30_000L
        private const val ECHO_MS = 30_000L
        private const val LISTED_MS = 10_000L
        private const val MAX_PAGES = 10

        /** The server part of a Matrix id, port included: `@me:example.org:8448` is on `example.org:8448`. */
        fun serverName(userId: String): String = userId.substringAfter(':')
    }
}
