package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.ThreadListEntriesListener
import org.matrix.rustcomponents.sdk.ThreadListItemEvent
import org.matrix.rustcomponents.sdk.ThreadListService
import org.matrix.rustcomponents.sdk.ThreadListUpdate
import uniffi.matrix_sdk_ui.ThreadListPaginationState

/** One thread, for a list of them. */
data class ThreadSummary(
    val roomId: String,
    /** The network of [roomId]; null unless the chat is several networks' together. */
    val network: Network?,
    val rootEventId: String,
    val startedBy: String,
    val startedByAvatarUrl: String?,
    /** What the first message says. */
    val text: String,
    val replies: Int,
    val latestBy: String?,
    val latestText: String?,
    val timestampMillis: Long,
)

data class ThreadListState(
    /** The ones with the newest replies first. */
    val threads: List<ThreadSummary> = emptyList(),
    val isLoading: Boolean = true,
    /** There are more further back; [ThreadList.loadMore] gets them. */
    val hasMore: Boolean = false,
    val error: String? = null,
)

/** Every thread in a chat, which may be several rooms with the same person. The server lists them, a page at a time. */
class ThreadList internal constructor(private val sources: List<Source>, private val ownUserId: String) : AutoCloseable {

    internal class Source(val roomId: String, val network: Network?, val room: Room)

    private class Service(val source: Source, val service: ThreadListService)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)
    private val services = sources.map { Service(it, it.room.threadListService()) }
    private val changed = Channel<Unit>(Channel.CONFLATED)

    private val _state = MutableStateFlow(ThreadListState())
    val state: StateFlow<ThreadListState> = _state.asStateFlow()

    private val handles = services.map { s ->
        s.service.subscribeToItemsUpdates(object : ThreadListEntriesListener {
            override fun onUpdate(updates: List<ThreadListUpdate>) {
                updates.forEach { it.destroy() }
                changed.trySend(Unit)
            }
        })
    }

    private val loading = AtomicBoolean(false)

    init {
        scope.launch {
            for (ignored in changed) _state.update { it.copy(threads = read()) }
        }
        loadMore()
    }

    private fun read(): List<ThreadSummary> = services
        .flatMap { s ->
            s.service.items().map { item ->
                try {
                    ThreadSummary(
                        roomId = s.source.roomId,
                        network = s.source.network.takeIf { services.size > 1 },
                        rootEventId = item.rootEvent.eventId,
                        startedBy = item.rootEvent.name(),
                        startedByAvatarUrl = TimelineMapper.avatarUrl(item.rootEvent.senderProfile),
                        text = item.rootEvent.text(),
                        replies = item.numReplies.toInt(),
                        latestBy = item.latestEvent?.name(),
                        latestText = item.latestEvent?.text(),
                        timestampMillis = (item.latestEvent ?: item.rootEvent).timestamp.toLong(),
                    )
                } finally {
                    item.destroy()
                }
            }
        }
        .sortedByDescending { it.timestampMillis }

    private fun ThreadListItemEvent.name() = if (sender == ownUserId) "You" else TimelineMapper.nameOf(senderProfile) ?: sender

    private fun ThreadListItemEvent.text() = content?.let(TimelineMapper::previewText) ?: "Message"

    /** Gets the next page, from every room that has one. */
    fun loadMore() {
        if (!loading.compareAndSet(false, true)) return
        _state.update { it.copy(isLoading = true, error = null) }
        scope.launch {
            var error: String? = null
            try {
                services.filterNot { it.reachedEnd() }.forEach { s ->
                    try {
                        s.service.paginate()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = "Couldn't get the threads: ${e.message ?: e}"
                    }
                }
                _state.update { ThreadListState(read(), isLoading = false, hasMore = services.any { s -> !s.reachedEnd() }, error = error) }
            } finally {
                loading.set(false)
            }
        }
    }

    private fun Service.reachedEnd() = (service.paginationState() as? ThreadListPaginationState.Idle)?.endReached == true

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        handles.forEach { it.cancel() }
        changed.close()
        scope.cancel()
    }
}
