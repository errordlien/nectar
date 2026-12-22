package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.pins.PinNotices
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.MergedConversation
import app.nectar.core.matrix.timeline.TimelineEntry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ChatSearchState(
    val section: ChatSection = ChatSection.All,
    val query: String = "",
    /** Newest first. */
    val items: List<ChatFind> = emptyList(),
    val searching: Boolean = true,
    /** The whole chat has been looked through. */
    val endReached: Boolean = false,
    /** Stopped after a long stretch with little in it; [ChatSearch.lookFurther] goes on. */
    val paused: Boolean = false,
    /** Older messages couldn't be fetched; [ChatSearch.lookFurther] tries again. */
    val failed: Boolean = false,
    /** The search index is still being filled for the first time. */
    val indexing: Boolean = false,
)

/**
 * Searches one chat: all of it, or only its images, videos, links, polls or
 * pinned messages. Without a query it lists what's there.
 *
 * Neither the SDK nor the homeserver can list an encrypted chat's media, so
 * this goes back through the chat's messages, a stretch at a time. Searching
 * everything asks [MessageSearch] first, which is faster, then goes further
 * back than the index does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSearch internal constructor(
    private val rooms: List<Pair<String, Network?>>,
    private val openLive: suspend (roomId: String) -> ConversationTimeline,
    private val openPinned: suspend (roomId: String) -> ConversationTimeline,
    private val messages: MessageSearch,
    indexing: StateFlow<MessageSearchState>,
) : AutoCloseable {

    private data class Input(val section: ChatSection = ChatSection.All, val query: String = "") {
        /** The whole chat is searched by its words, which the index and server can do. */
        val byWords: Boolean get() = section == ChatSection.All && SearchQuery.isSearchable(query)
    }

    private data class Progress(val input: Input, val loading: Boolean = true, val paused: Boolean = false, val failed: Boolean = false)

    /**
     * One room's pinned messages. [timeline] has those pinned for everyone;
     * [own] the rest, which are fetched one at a time. Null until that's done.
     */
    private class Pinned(val roomId: String, val network: Network?, val timeline: ConversationTimeline) {
        val own = MutableStateFlow<List<TimelineEntry>?>(null)

        suspend fun followOwn() {
            val fetched = HashMap<String, TimelineEntry.Message>()
            combine(timeline.pinnedIds, timeline.info) { all, info -> all - info.pinnedEventIds.toSet() }
                .distinctUntilChanged()
                .collectLatest { ids ->
                    if (own.value != null) own.value = ids.mapNotNull { fetched[it] }
                    for (id in ids - fetched.keys) {
                        try {
                            fetched[id] = timeline.message(id) ?: continue
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            continue // Gone, or offline: left out, and tried again when the pins change.
                        }
                        own.value = ids.mapNotNull { fetched[it] }
                    }
                    own.value = ids.mapNotNull { fetched[it] }
                }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val roomId = rooms.first().first
    private val networks = rooms.toMap()
    private val input = MutableStateFlow(Input())
    private val progress = MutableStateFlow(Progress(Input()))
    private val wanted = MutableStateFlow(PAGE)
    private val more = Channel<Unit>(Channel.CONFLATED)

    /** Opened when first needed; closed with this. */
    private val conversation = MutableStateFlow<MergedConversation?>(null)
    private val pinned = MutableStateFlow<List<Pinned>?>(null)

    /** The search [findPinNotices] last finished for; asking again for the same one goes further back. */
    private var noticesFoundFor: Input? = null

    @Volatile
    private var closed = false

    private val history: Flow<List<TimelineEntry>> = conversation.flatMapLatest { it?.entries ?: flowOf(emptyList()) }
    private val pins: Flow<List<TimelineEntry>> = pinned.flatMapLatest { open ->
        if (open.isNullOrEmpty()) flowOf(emptyList()) else combine(open.map { p -> combine(p.timeline.entries, p.own) { all, own -> p to all + own.orEmpty() } }) { pinnedEntries(it.toList()) }
    }

    private val source: Flow<Pair<Input, List<TimelineEntry>>> = input.flatMapLatest { i ->
        (if (i.section == ChatSection.Pinned) pins else history).map { i to it }
    }

    val state: StateFlow<ChatSearchState> = combine(source, messages.state, progress, conversationStart(), indexing) { (i, entries), found, p, atStart, index ->
        val asked = !i.byWords || found.query == i.query
        val loading = p.input != i || p.loading
        ChatSearchState(
            section = i.section,
            query = i.query,
            items = items(i, entries, found),
            searching = loading,
            endReached = !loading && !p.failed && (i.section == ChatSection.Pinned && !p.paused || atStart && asked && (!i.byWords || found.endReached)),
            paused = !loading && p.paused,
            failed = !loading && p.failed,
            indexing = i.byWords && index.indexing,
        )
    }.stateIn(scope, SharingStarted.Eagerly, ChatSearchState())

    init {
        scope.launch {
            input.collectLatest { i ->
                more.tryReceive() // left over from the previous search
                wanted.value = PAGE
                progress.value = Progress(i)
                messages.setQuery(if (i.byWords) i.query else "")
                if (i.query.isNotEmpty()) delay(TYPING_PAUSE_MS)
                while (true) {
                    progress.value = Progress(i)
                    progress.value = try {
                        Progress(i, loading = false, paused = !load(i))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Progress(i, loading = false, failed = true)
                    }
                    more.receive()
                }
            }
        }
        // The index pages through every chat's results, so one page may hold few from this one, or none.
        scope.launch {
            combine(messages.state, wanted) { found, _ -> found }.collect { found ->
                val i = input.value
                if (i.byWords && found.query == i.query && !found.searching && !found.endReached && !enough(i)) messages.loadMore()
            }
        }
    }

    fun setSection(section: ChatSection) = input.update { it.copy(section = section) }

    fun setQuery(text: String) = input.update { it.copy(query = text.trim()) }

    /** Loads older results; call when the list nears its end. */
    fun loadMore() {
        val s = state.value
        if (!s.paused && !s.failed) lookFurther()
    }

    /** Goes on after [ChatSearchState.paused] or [ChatSearchState.failed]. */
    fun lookFurther() {
        val s = state.value
        if (s.searching || s.endReached) return
        wanted.value = s.items.size + PAGE
        more.trySend(Unit)
    }

    private fun items(i: Input, entries: List<TimelineEntry>, found: MessageSearchState): List<ChatFind> {
        val loaded = ChatFinds.inMessages(entries, i.section, i.query, roomId)
        if (!i.byWords) return loaded
        // While a longer query is being asked, narrow down what the shorter one found.
        val hits = if (found.query == i.query) found.hits else found.hits.filter { SearchQuery.matches(it.text, i.query) }
        return ChatFinds.merge(loaded, hits, networks)
    }

    private fun enough(i: Input): Boolean =
        items(i, conversation.value?.entries?.value.orEmpty(), messages.state.value).size >= wanted.value

    /** Loads until there are [wanted] results. False if it gave up for now with history left. */
    private suspend fun load(i: Input): Boolean {
        if (i.section == ChatSection.Pinned) {
            loadPinned()
            return findPinNotices(i)
        }
        if (i.byWords) {
            // Not for long: words common in other chats can keep the index busy, while this chat's history is at hand.
            withTimeoutOrNull(INDEX_WAIT_MS) {
                messages.state.first { it.query == i.query && !it.searching && (it.endReached || enough(i)) }
            }
        }
        val chat = openChat()
        repeat(MAX_PAGES) {
            if (enough(i) || chat.loadOlder(EVENTS_PER_PAGE)) return true
            // The messages arrive separately, a moment after the call returns.
            delay(SETTLE_MS)
        }
        return enough(i)
    }

    private suspend fun openChat(): MergedConversation = conversation.value ?: MergedConversation.open(rooms, openLive).also {
        conversation.value = it
        if (closed) it.close()
    }

    private suspend fun loadPinned() {
        val open = pinned.value ?: openPinnedRooms()
        // They arrive once fetched. One that can't be never does, so don't wait for that forever.
        withTimeoutOrNull(PINNED_WAIT_MS) {
            open.filter { it.timeline.info.value.pinnedEventIds.isNotEmpty() }.forEach { p -> p.timeline.entries.first { it.isNotEmpty() } }
            open.forEach { p -> p.own.first { it != null } }
        }
    }

    /**
     * WhatsApp and Signal pins are only mentioned in the chat's history (see
     * [PinNotices]), and each timeline notes the ones it loads. Goes back
     * through some of it, once and not for every query; false if there's more.
     */
    private suspend fun findPinNotices(i: Input): Boolean {
        if (pinned.value.orEmpty().none { (it.network ?: it.timeline.info.value.network) in PinNotices.NETWORKS }) return true
        val chat = openChat()
        val before = noticesFoundFor
        if (before != null && before != i) {
            noticesFoundFor = i
            return chat.reachedStart.value
        }
        repeat(MAX_PAGES) {
            if (chat.loadOlder(EVENTS_PER_PAGE)) {
                noticesFoundFor = i
                return true
            }
            delay(SETTLE_MS)
        }
        noticesFoundFor = i
        return false
    }

    private suspend fun openPinnedRooms(): List<Pinned> {
        val open = ArrayList<Pinned>(rooms.size)
        try {
            rooms.forEachIndexed { index, (id, network) ->
                try {
                    open += Pinned(id, network, openPinned(id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // As for the chat itself: a linked one that fails is left out.
                    if (index == 0) throw e
                }
            }
        } catch (e: Throwable) {
            open.forEach { it.timeline.close() }
            throw e
        }
        pinned.value = open
        open.forEach { p -> scope.launch { p.followOwn() } }
        if (closed) open.forEach { it.timeline.close() }
        return open
    }

    private fun pinnedEntries(open: List<Pair<Pinned, List<TimelineEntry>>>): List<TimelineEntry> = open
        .flatMap { (p, entries) ->
            entries.filterIsInstance<TimelineEntry.Message>()
                .map { if (rooms.size > 1) it.copy(roomId = p.roomId, network = p.network) else it }
        }
        .sortedBy { it.timestampMillis }

    private fun conversationStart(): Flow<Boolean> = conversation.flatMapLatest { it?.reachedStart ?: flowOf(false) }

    override fun close() {
        closed = true
        scope.cancel()
        messages.close()
        conversation.value?.close()
        pinned.value?.forEach { it.timeline.close() }
    }

    private companion object {
        /** Results loaded at a time. */
        const val PAGE = 30
        const val EVENTS_PER_PAGE = 100

        /** Up to this many pages are gone through before asking whether to go on. */
        const val MAX_PAGES = 20
        const val SETTLE_MS = 50L
        const val TYPING_PAUSE_MS = 250L
        const val INDEX_WAIT_MS = 10_000L
        const val PINNED_WAIT_MS = 10_000L
    }
}
