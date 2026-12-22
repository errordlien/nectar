package app.nectar.core.matrix.pins

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One chat's [PinRecords], kept in your account data so every device has them.
 * Only event ids are stored, not what the messages say.
 */
class RoomPins internal constructor(
    private val read: suspend () -> String?,
    private val write: suspend (String) -> Unit,
    scope: CoroutineScope,
) {
    private val _records = MutableStateFlow(PinRecords())
    val records: StateFlow<PinRecords> = _records.asStateFlow()

    private val saving = Mutex()
    private val unsaved = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (change in unsaved) {
                // History arrives in bursts; save once for all of it.
                delay(SAVE_DELAY_MS)
                try {
                    save(PinRecords())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Offline: still kept here, and saved with the next change.
                }
            }
        }
    }

    /** Picks up what other devices saved. */
    suspend fun reload() {
        try {
            val stored = PinRecords.decode(read())
            _records.update { it.merge(stored) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next reload gets it.
        }
    }

    /** Takes in changes read from the chat's history. */
    fun observe(seen: PinRecords) {
        val before = _records.value
        _records.update { it.merge(seen) }
        if (_records.value != before) unsaved.trySend(Unit)
    }

    /** Pins or unpins [eventId] for you. Throws if it can't be saved. */
    suspend fun set(eventId: String, pinned: Boolean) =
        save(_records.value.change(eventId, pinned, System.currentTimeMillis()))

    /** The store lags behind our own writes, but merging what we have here on top makes up for that. */
    private suspend fun save(change: PinRecords) = saving.withLock {
        val stored = PinRecords.decode(read())
        val next = stored.merge(_records.value).merge(change)
        if (next != stored) write(next.encode())
        _records.update { it.merge(next) }
    }

    private companion object {
        const val SAVE_DELAY_MS = 2_000L
    }
}

/** Every chat's [RoomPins], shared by all views of the same chat. */
internal class PinStore(
    private val read: suspend (type: String) -> String?,
    private val write: suspend (type: String, content: String) -> Unit,
    private val scope: CoroutineScope,
) {
    private val rooms = ConcurrentHashMap<String, RoomPins>()

    fun room(roomId: String): RoomPins = rooms.computeIfAbsent(roomId) {
        // The SDK can't write a room's own account data, so it's one global event per chat.
        val type = "$EVENT_TYPE.$roomId"
        RoomPins({ read(type) }, { write(type, it) }, scope)
    }

    private companion object {
        const val EVENT_TYPE = "app.nectar.pins"
    }
}
