package app.nectar.core.matrix.search

import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.rooms.toSummary
import app.nectar.core.matrix.timeline.TimelineMapper
import app.nectar.core.matrix.util.ListDiff
import app.nectar.core.matrix.util.apply
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.SearchService
import org.matrix.rustcomponents.sdk.SearchServiceResult
import org.matrix.rustcomponents.sdk.SearchServiceResultsListener
import org.matrix.rustcomponents.sdk.SearchServiceResultsUpdate
import org.matrix.rustcomponents.sdk.TaskHandle
import uniffi.matrix_sdk.SearchBackfillStrategy
import uniffi.matrix_sdk_ui.SearchServicePaginationState

/**
 * Where the message index stands between launches.
 *
 * @param stamp touched each time a sweep of older messages completes
 * @param persistent the index itself is on disk, so a recent sweep needn't be repeated
 */
class SearchIndexFiles(val stamp: File, val persistent: Boolean)

/**
 * Searches what messages say, in every chat you're in.
 *
 * Two sources, merged: the SDK's index on this device, which includes
 * encrypted chats and goes back about three months, and the homeserver's
 * search, which covers all history but only of unencrypted chats.
 *
 * One per session, so results are still there when you come back from a chat,
 * and one for each [ChatSearch], which looks only in that chat's rooms.
 */
class MessageSearch internal constructor(
    private val client: Client,
    private val ownUserId: String,
    private val files: SearchIndexFiles?,
    /** The rooms to search; null for every chat. */
    private val onlyIn: Set<String>? = null,
    /** Whether the active profile shows a chat. */
    private val shows: (RoomSummary) -> Boolean = { true },
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = ServerSearch(client)
    private val query = MutableStateFlow("")
    private val more = Channel<Unit>(Channel.CONFLATED)
    private val indexingStarted = AtomicBoolean(false)
    private var backfill: TaskHandle? = null

    private val _state = MutableStateFlow(MessageSearchState())
    val state: StateFlow<MessageSearchState> = _state.asStateFlow()

    init {
        scope.launch {
            query.collectLatest { text ->
                try {
                    run(text)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Search breaking mustn't take the app down, or stop the next search.
                    _state.update { MessageSearchState(query = text, endReached = true, failed = true, indexing = it.indexing) }
                }
            }
        }
    }

    /** Searches for [text] as it's typed; blank or a single letter clears the results. */
    fun setQuery(text: String) {
        query.value = text.trim()
    }

    /** Loads older results; call when the list nears its end. */
    fun loadMore() {
        val s = _state.value
        if (!s.searching && !s.endReached) more.trySend(Unit)
    }

    /**
     * Fetches the last three months of every chat into the index, slowly and in
     * the background. Call once the app is on screen; further calls, and
     * launches within a day of a finished sweep, do nothing.
     */
    fun startIndexing() {
        if (!indexingStarted.compareAndSet(false, true)) return
        scope.launch {
            // Let the chat list settle first.
            delay(INDEXING_DELAY_MS)
            val stamp = files?.stamp
            val finishedBefore = stamp?.exists() == true
            val age = System.currentTimeMillis() - (stamp?.lastModified() ?: 0L)
            if (files?.persistent == true && finishedBefore && age < TimeUnit.DAYS.toMillis(1)) return@launch
            _state.update { it.copy(indexing = !finishedBefore) }
            try {
                val task = client.runSearchBackfill(SearchBackfillStrategy.FOREGROUND)
                backfill = task
                while (!task.isFinished()) delay(INDEXING_POLL_MS)
                stamp?.writeText("")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Tried again next launch; new messages are indexed regardless.
            }
            _state.update { it.copy(indexing = false) }
        }
    }

    private suspend fun run(query: String) {
        if (!SearchQuery.isSearchable(query)) {
            _state.update { MessageSearchState(indexing = it.indexing) }
            return
        }
        _state.update { it.copy(searching = true) }
        delay(TYPING_PAUSE_MS)
        more.tryReceive() // left over from the previous query
        val service = client.searchService()
        var results: TaskHandle? = null
        try {
            coroutineScope {
                val merged = Merged(query)
                // Rust calls the listener on its own threads; a channel keeps the updates in order.
                val incoming = Channel<List<SearchServiceResultsUpdate>>(Channel.UNLIMITED)
                launch {
                    val hits = mutableListOf<MessageHit?>()
                    for (batch in incoming) {
                        batch.forEach { hits.apply(it.toDiff()) }
                        merged.local(hits.filterNotNull())
                    }
                }
                results = service.subscribeToResults(object : SearchServiceResultsListener {
                    override fun onUpdate(updates: List<SearchServiceResultsUpdate>) {
                        incoming.trySend(updates)
                    }
                })
                val local = LocalPages(service, query)
                val remote = ServerPages(query, merged)
                while (true) {
                    _state.update { it.copy(searching = true) }
                    val a = async { local.next() }
                    val b = async { remote.next() }
                    a.await()
                    b.await()
                    merged.finishPage(endReached = local.ended && remote.ended, failed = local.failed && remote.failed)
                    if (local.ended && remote.ended) break
                    more.receive()
                }
                // Stay subscribed: the last results may still be on their way from Rust.
                awaitCancellation()
            }
        } finally {
            results?.cancel()
            service.destroy()
        }
    }

    /** The current query's hits from both sources. */
    private inner class Merged(private val query: String) {
        private val lock = Mutex()
        private var local = emptyList<MessageHit>()
        private var server = emptyList<MessageHit>()

        suspend fun local(hits: List<MessageHit>) = lock.withLock {
            local = hits
            // The first update is an empty list; keep the last query's results up until there are new ones.
            if (hits.isNotEmpty() || _state.value.query == query) publish()
        }

        suspend fun addServer(hits: List<MessageHit>) = lock.withLock {
            server = server + hits
            if (hits.isNotEmpty()) publish()
        }

        suspend fun finishPage(endReached: Boolean, failed: Boolean) = lock.withLock {
            publish()
            _state.update { it.copy(searching = false, endReached = endReached, failed = failed) }
        }

        private fun publish() {
            val hits = MessageHit.merge(local, server)
            _state.update { if (it.query == query) it.copy(hits = hits) else it.copy(query = query, hits = hits, endReached = false, failed = false) }
        }
    }

    private class LocalPages(private val service: SearchService, private val query: String) {
        var ended = false
            private set
        var failed = false
            private set
        private var started = false

        suspend fun next() {
            if (ended) return
            try {
                if (!started) {
                    started = true
                    start()
                    // Loads a page too, but only asking for another says whether there is one.
                }
                service.paginate()
                ended = (service.paginationState() as? SearchServicePaginationState.Idle)?.endReached == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Usually a message that had to be fetched while offline. The SDK can't resume after that.
                failed = true
                ended = true
            }
        }

        private suspend fun start() {
            try {
                service.setQuery(SearchQuery.prefixQuery(query))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                service.setQuery(SearchQuery.wholeWordQuery(query))
            }
        }
    }

    private inner class ServerPages(private val query: String, private val merged: Merged) {
        var ended = false
            private set
        var failed = false
            private set
        private var nextBatch: String? = null

        suspend fun next() {
            if (ended) return
            // The server is only asked once you've stopped typing for a moment.
            if (nextBatch == null) delay(SERVER_PAUSE_MS)
            val page = server.page(query, nextBatch, onlyIn)
            if (page == null) failed = true
            nextBatch = page?.nextBatch
            ended = nextBatch == null
            merged.addServer(
                page?.hits.orEmpty().mapNotNull { hit ->
                    val room = joinedRoom(hit.roomId) ?: return@mapNotNull null
                    MessageHit(room, hit.eventId, hit.senderId, hit.senderName, hit.senderId == ownUserId, hit.timestampMillis, hit.text)
                },
            )
        }
    }

    /** The chat [roomId], or null if you've left it (the server also searches those), or the profile doesn't show it. */
    private suspend fun joinedRoom(roomId: String): RoomSummary? = try {
        client.getRoom(roomId)?.use { room -> if (room.membership() == Membership.JOINED) room.toSummary().takeIf(shows) else null }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun SearchServiceResultsUpdate.toDiff(): ListDiff<MessageHit?> = when (this) {
        is SearchServiceResultsUpdate.Append -> ListDiff.Append(values.map { it.toHit() })
        is SearchServiceResultsUpdate.Clear -> ListDiff.Clear
        is SearchServiceResultsUpdate.PushFront -> ListDiff.PushFront(value.toHit())
        is SearchServiceResultsUpdate.PushBack -> ListDiff.PushBack(value.toHit())
        is SearchServiceResultsUpdate.PopFront -> ListDiff.PopFront
        is SearchServiceResultsUpdate.PopBack -> ListDiff.PopBack
        is SearchServiceResultsUpdate.Insert -> ListDiff.Insert(index.toInt(), value.toHit())
        is SearchServiceResultsUpdate.Set -> ListDiff.Set(index.toInt(), value.toHit())
        is SearchServiceResultsUpdate.Remove -> ListDiff.Remove(index.toInt())
        is SearchServiceResultsUpdate.Truncate -> ListDiff.Truncate(length.toInt())
        is SearchServiceResultsUpdate.Reset -> ListDiff.Reset(values.map { it.toHit() })
    }

    /** Null keeps the SDK's indexes right for a result that can't be shown. */
    private suspend fun SearchServiceResult.toHit(): MessageHit? = when (this) {
        is SearchServiceResult.Message -> {
            // The index can't be asked for one room, so the others' results are dropped here.
            val room = if (onlyIn == null || roomId in onlyIn) joinedRoom(roomId) else null
            val text = TimelineMapper.searchText(result.content)
            if (room == null || text == null) null else MessageHit(
                room = room,
                eventId = result.eventId,
                senderId = result.sender,
                senderName = (result.senderProfile as? ProfileDetails.Ready)?.displayName,
                isOwn = result.sender == ownUserId,
                timestampMillis = result.timestamp.toLong(),
                text = text,
            )
        }
    }

    override fun close() {
        backfill?.cancel()
        scope.cancel()
    }

    private companion object {
        const val TYPING_PAUSE_MS = 250L
        const val SERVER_PAUSE_MS = 350L
        const val INDEXING_DELAY_MS = 15_000L
        const val INDEXING_POLL_MS = 10_000L
    }
}
