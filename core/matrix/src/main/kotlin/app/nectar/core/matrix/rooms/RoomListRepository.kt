package app.nectar.core.matrix.rooms

import app.nectar.core.matrix.profiles.ProfileView
import app.nectar.core.matrix.timeline.TimelineMapper
import app.nectar.core.matrix.util.ListDiff
import app.nectar.core.matrix.util.apply
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.LatestEventValue
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import uniffi.matrix_sdk_base.EncryptionState
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomList
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind
import org.matrix.rustcomponents.sdk.RoomListEntriesListener
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate
import org.matrix.rustcomponents.sdk.RoomListEntriesWithDynamicAdaptersResult
import org.matrix.rustcomponents.sdk.RoomListLoadingState
import org.matrix.rustcomponents.sdk.RoomListLoadingStateListener
import org.matrix.rustcomponents.sdk.RoomListService
import org.matrix.rustcomponents.sdk.TaskHandle
import uniffi.matrix_sdk_ui.RoomListFilterCategory
import uniffi.matrix_sdk_ui.RoomListFilterReadReceipts

/**
 * The chat list, backed by the SDK's [RoomListService] (sliding sync). The SDK
 * keeps it sorted by recency and streams diffs; this class turns them into
 * [RoomSummary] rows. Filtering and paging happen inside the SDK.
 */
class RoomListRepository internal constructor(
    private val roomListService: RoomListService,
    /** What the active profile shows. */
    private val view: StateFlow<ProfileView>,
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handles = mutableListOf<TaskHandle>()

    // Held so the Rust side keeps the streams alive.
    private var roomList: RoomList? = null
    private var entries: RoomListEntriesWithDynamicAdaptersResult? = null
    private var controller: RoomListDynamicEntriesController? = null
    private val sideLists = mutableListOf<SideList>()

    private val _favourites = MutableStateFlow<List<RoomSummary>>(emptyList())

    /**
     * Favourite chats, most recent first, independent of [setFilter] so the
     * favourites row above the filter chips is always complete.
     */
    val favourites: StateFlow<List<RoomSummary>> by lazy {
        combine(_favourites, view) { rooms, view -> rooms.filter(view::shows) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    private val _spaceInvites = MutableStateFlow<List<RoomSummary>>(emptyList())

    /** Spaces you're invited to. The chat list leaves spaces out, so they'd go unseen there. */
    val spaceInvites: StateFlow<List<RoomSummary>> = _spaceInvites.asStateFlow()

    private val _state = MutableStateFlow(RoomListState())

    /** The chats the filter lets through, whether the active profile shows them or not. */
    internal val everyProfile: StateFlow<RoomListState> = _state.asStateFlow()

    /** The chats the active profile shows. */
    val state: StateFlow<RoomListState> by lazy {
        combine(_state, view) { list, view -> RoomListState(list.rooms.filter(view::shows), list.loaded && view.ready) }
            .stateIn(scope, SharingStarted.Eagerly, RoomListState())
    }

    private var filter = RoomFilter.All
    private var query = ""

    /** Rooms on the account, once sliding sync has said. */
    @Volatile private var maxRooms: Int? = null

    /**
     * Keep the whole list loaded instead of one page. Sorting by anything but
     * recency, or filtering by bridge, happens on our side and is only right
     * over every room.
     */
    @Volatile private var loadAll = false

    /** A profile that leaves chats out does that on our side too. */
    private val needsAll get() = loadAll || view.value.hidesAnything

    private val updates = Channel<List<RoomListEntriesUpdate>>(Channel.UNLIMITED)

    internal suspend fun start() {
        scope.launch {
            val rows = mutableListOf<RoomSummary>()
            for (batch in updates) {
                batch.forEach { rows.apply(it.toDiff()) }
                _state.update { it.copy(rooms = rows.toList()) }
            }
        }
        scope.launch { view.map { it.hidesAnything }.distinctUntilChanged().collect { fillIfLoadingAll() } }
        val list = roomListService.allRooms()
        roomList = list
        val loading = list.loadingState(object : RoomListLoadingStateListener {
            override fun onUpdate(state: RoomListLoadingState) = onLoadingState(state)
        })
        handles += loading.stateStream
        onLoadingState(loading.state)

        val result = list.entriesWithDynamicAdapters(
            PAGE_SIZE.toUInt(),
            object : RoomListEntriesListener {
                override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                    updates.trySend(roomEntriesUpdate)
                }
            },
        )
        entries = result
        handles += result.entriesStream()
        controller = result.controller()
        // Nothing is emitted until a filter is set.
        applyFilter()
        fillIfLoadingAll()
        startSideLists(list)
    }

    /** More streams over the same list, each with a filter that stays. */
    private fun startSideLists(list: RoomList) {
        startSideList(
            list,
            _favourites,
            RoomListEntriesDynamicFilterKind.NonLeft,
            RoomListEntriesDynamicFilterKind.NonSpace,
            RoomListEntriesDynamicFilterKind.DeduplicateVersions,
            RoomListEntriesDynamicFilterKind.Favourite,
        )
        startSideList(list, _spaceInvites, RoomListEntriesDynamicFilterKind.Space, RoomListEntriesDynamicFilterKind.Invite)
    }

    private fun startSideList(list: RoomList, into: MutableStateFlow<List<RoomSummary>>, vararg filter: RoomListEntriesDynamicFilterKind) {
        val updates = Channel<List<RoomListEntriesUpdate>>(Channel.UNLIMITED)
        scope.launch {
            val rows = mutableListOf<RoomSummary>()
            for (batch in updates) {
                batch.forEach { rows.apply(it.toDiff()) }
                into.value = rows.toList()
            }
        }
        val result = list.entriesWithDynamicAdapters(
            SIDE_LIST_PAGE_SIZE.toUInt(),
            object : RoomListEntriesListener {
                override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                    updates.trySend(roomEntriesUpdate)
                }
            },
        )
        handles += result.entriesStream()
        val controller = result.controller()
        sideLists += SideList(result, controller, updates)
        controller.setFilter(RoomListEntriesDynamicFilterKind.All(filter.toList()))
    }

    /** Held so the Rust side keeps the stream alive. */
    private class SideList(
        val entries: RoomListEntriesWithDynamicAdaptersResult,
        @Suppress("unused") val controller: RoomListDynamicEntriesController,
        val updates: Channel<List<RoomListEntriesUpdate>>,
    )

    /** Narrows the list. [query] fuzzy-matches room names. */
    fun setFilter(filter: RoomFilter, query: String = this.query) {
        this.filter = filter
        this.query = query
        applyFilter()
    }

    /** Asks the SDK for another page of rooms; call when the list nears its end. */
    fun loadMore() {
        controller?.addOnePage()
    }

    /** Looks up a room the list already knows about. */
    internal fun room(roomId: String): Room = roomListService.room(roomId)

    /**
     * Loads the whole chat list instead of a page at a time, for orders and
     * filters the SDK can't apply itself. Turning it off keeps what's loaded.
     */
    fun setLoadAll(enabled: Boolean) {
        if (loadAll == enabled) return
        loadAll = enabled
        fillIfLoadingAll()
    }

    /**
     * The SDK grows its window a page per call and stops at the room count,
     * so enough calls to cover every room load them all; extra calls do nothing.
     */
    private fun fillIfLoadingAll() {
        if (!needsAll) return
        val c = controller ?: return
        val max = maxRooms ?: return
        repeat(max / PAGE_SIZE + 1) { c.addOnePage() }
    }

    /**
     * Joined members other than [ownUserId], fetched from the server if the
     * store doesn't have them. For rooms whose sync carried no heroes (Synapse
     * only sends heroes for rooms without a name, and bridges name their DMs).
     */
    internal suspend fun otherJoinedMembers(roomId: String, ownUserId: String): List<MemberHero> =
        room(roomId).use { room ->
            room.members().use { iterator ->
                val out = ArrayList<MemberHero>()
                while (true) {
                    val chunk = iterator.nextChunk(50u) ?: break
                    chunk.forEach { m ->
                        if (m.membership == MembershipState.Join && m.userId != ownUserId) {
                            out += MemberHero(RoomHero(m.userId, m.displayName, m.avatarUrl), m.isServiceMember)
                        }
                    }
                }
                out
            }
        }

    /** Details of [roomIds] whatever the list is filtered to; ones that can't be read are left out. */
    suspend fun summaries(roomIds: List<String>): List<RoomSummary> = roomIds.mapNotNull { id ->
        try {
            room(id).use { it.toSummary() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Tells sliding sync to keep full state for [roomIds] (e.g. the open conversation). */
    internal suspend fun subscribe(roomIds: List<String>) {
        try {
            roomListService.setRoomSubscriptions(roomIds)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only an optimisation: the timeline paginates either way.
        }
    }

    private fun applyFilter() {
        val kinds = buildList {
            add(RoomListEntriesDynamicFilterKind.NonLeft)
            add(RoomListEntriesDynamicFilterKind.NonSpace)
            add(RoomListEntriesDynamicFilterKind.DeduplicateVersions)
            when (filter) {
                RoomFilter.All -> Unit
                RoomFilter.People -> add(RoomListEntriesDynamicFilterKind.Category(RoomListFilterCategory.PEOPLE))
                RoomFilter.Groups -> add(RoomListEntriesDynamicFilterKind.Category(RoomListFilterCategory.GROUP))
                RoomFilter.Unread -> add(
                    RoomListEntriesDynamicFilterKind.ReadReceipts(RoomListFilterReadReceipts.MESSAGES),
                )
                RoomFilter.Favourites -> add(RoomListEntriesDynamicFilterKind.Favourite)
                RoomFilter.Invites -> add(RoomListEntriesDynamicFilterKind.Invite)
            }
            if (query.isNotBlank()) add(RoomListEntriesDynamicFilterKind.FuzzyMatchRoomName(query.trim()))
        }
        controller?.setFilter(RoomListEntriesDynamicFilterKind.All(kinds))
    }

    private fun onLoadingState(state: RoomListLoadingState) {
        val loaded = state is RoomListLoadingState.Loaded
        if (state is RoomListLoadingState.Loaded) {
            maxRooms = state.maximumNumberOfRooms?.toInt()
            fillIfLoadingAll()
        }
        _state.update { it.copy(loaded = loaded) }
    }

    private suspend fun RoomListEntriesUpdate.toDiff(): ListDiff<RoomSummary> = when (this) {
        is RoomListEntriesUpdate.Append -> ListDiff.Append(values.map { it.toSummary() })
        is RoomListEntriesUpdate.Clear -> ListDiff.Clear
        is RoomListEntriesUpdate.PushFront -> ListDiff.PushFront(value.toSummary())
        is RoomListEntriesUpdate.PushBack -> ListDiff.PushBack(value.toSummary())
        is RoomListEntriesUpdate.PopFront -> ListDiff.PopFront
        is RoomListEntriesUpdate.PopBack -> ListDiff.PopBack
        is RoomListEntriesUpdate.Insert -> ListDiff.Insert(index.toInt(), value.toSummary())
        is RoomListEntriesUpdate.Set -> ListDiff.Set(index.toInt(), value.toSummary())
        is RoomListEntriesUpdate.Remove -> ListDiff.Remove(index.toInt())
        is RoomListEntriesUpdate.Truncate -> ListDiff.Truncate(length.toInt())
        is RoomListEntriesUpdate.Reset -> ListDiff.Reset(values.map { it.toSummary() })
    }

    override fun close() {
        handles.forEach { it.cancel() }
        handles.clear()
        updates.close()
        sideLists.forEach { it.updates.close() }
        scope.cancel()
        entries?.destroy()
        sideLists.forEach { it.entries.destroy() }
        sideLists.clear()
        roomList?.destroy()
        entries = null
        roomList = null
        controller = null
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val SIDE_LIST_PAGE_SIZE = 100
    }
}

internal suspend fun Room.toSummary(): RoomSummary {
    val info = roomInfo()
    val latest = runCatching { latestEvent() }.getOrNull()
    var text: String? = null
    var sender: String? = null
    var timestamp: Long? = null
    when (latest) {
        is LatestEventValue.Remote -> {
            text = TimelineMapper.previewText(latest.content)
            sender = if (latest.isOwn) "You" else latest.profile.name() ?: latest.sender
            timestamp = latest.timestamp.toLong()
        }
        is LatestEventValue.Local -> {
            text = TimelineMapper.previewText(latest.content)
            sender = "You"
            timestamp = latest.timestamp.toLong()
        }
        is LatestEventValue.RemoteInvite -> {
            text = "Invited you"
            sender = latest.inviterProfile.name() ?: latest.inviter
        }
        else -> Unit
    }
    return RoomSummary(
        roomId = info.id,
        name = info.displayName ?: info.id,
        avatarUrl = info.avatarUrl,
        isDirect = info.isDirect,
        isInvite = info.membership == Membership.INVITED,
        isFavourite = info.isFavourite,
        heroIds = info.heroes.map { it.userId },
        heroes = info.heroes.map { RoomHero(it.userId, it.displayName, it.avatarUrl) },
        serviceMemberIds = info.serviceMembers,
        lastMessage = text,
        lastMessageSender = sender,
        lastMessageTimestampMillis = timestamp,
        unreadMessages = info.numUnreadMessages.toInt(),
        unreadMentions = info.numUnreadMentions.toInt(),
        isMarkedUnread = info.isMarkedUnread,
        isMuted = info.cachedUserDefinedNotificationMode == RoomNotificationMode.MUTE,
        isLowPriority = info.isLowPriority,
        isEncrypted = info.encryptionState == EncryptionState.ENCRYPTED,
        joinedMembers = info.joinedMembersCount.toLong(),
    )
}

private fun ProfileDetails.name(): String? = (this as? ProfileDetails.Ready)?.displayName
