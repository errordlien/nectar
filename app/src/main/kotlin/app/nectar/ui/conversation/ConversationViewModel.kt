package app.nectar.ui.conversation

import android.app.Application
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.scheduling.ScheduledMessage
import kotlin.coroutines.cancellation.CancellationException
import app.nectar.core.matrix.timeline.ConversationInfo
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.TimelineEntry
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Holds the open conversation across configuration changes. Owns the
 * [ConversationTimeline]: opening another room or going back closes it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewModel(private val app: Application) : ViewModel() {

    private var session: MatrixSession? = null
    private var roomId: String? = null
    private var opening: Job? = null
    private val conversation = MutableStateFlow<ConversationTimeline?>(null)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val entries: StateFlow<List<TimelineEntry>> = conversation
        .flatMapLatest { it?.entries ?: flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True once the timeline is open and the composer can send. */
    val ready: StateFlow<Boolean> = conversation
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val info: StateFlow<ConversationInfo?> = conversation
        .flatMapLatest { it?.info ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val paginating: StateFlow<Boolean> = conversation
        .flatMapLatest { it?.paginating ?: flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val reachedStart: StateFlow<Boolean> = conversation
        .flatMapLatest { it?.reachedStart ?: flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val openRoom = MutableStateFlow<Pair<MatrixSession, String>?>(null)

    /** Messages scheduled in this chat, soonest first. */
    val scheduled: StateFlow<List<ScheduledMessage>> = openRoom
        .flatMapLatest { open ->
            open?.let { (s, id) -> s.scheduler.messages.map { all -> all.filter { it.roomId == id } } }
                ?: flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Shows [roomId]; a no-op if it's already open on this [session]. */
    fun open(session: MatrixSession, roomId: String) {
        if (this.session === session && this.roomId == roomId) return
        closeConversation()
        this.session = session
        this.roomId = roomId
        openRoom.value = session to roomId
        opening = viewModelScope.launch {
            runCatching { session.openConversation(roomId) }
                .onSuccess {
                    conversation.value = it
                    // Fill the first screen; the list asks for more as you scroll up.
                    it.paginateBackwards()
                }
                .onFailure { if (it !is CancellationException) _error.value = "Couldn't open this chat: ${it.message ?: it}" }
        }
    }

    fun closeConversation() {
        opening?.cancel()
        opening = null
        conversation.value?.close()
        conversation.value = null
        session = null
        roomId = null
        openRoom.value = null
    }

    fun loadOlder() {
        conversation.value?.paginateBackwards()
    }

    fun markAsRead() {
        val c = conversation.value ?: return
        viewModelScope.launch { c.markAsRead() }
    }

    /**
     * Queues [text]. Returns false (and sends nothing) if the chat isn't open
     * yet; [onFailed] gets the text back if queueing fails, to restore the draft.
     */
    fun send(text: String, onFailed: (String) -> Unit): Boolean {
        val c = conversation.value ?: return false
        viewModelScope.launch {
            runCatching { c.sendText(text) }.onFailure {
                onFailed(text)
                report("Couldn't send", it)
            }
        }
        return true
    }

    fun retrySend(target: EventRef) {
        val c = conversation.value ?: return
        viewModelScope.launch {
            runCatching { c.retrySend(target) }.onFailure { report("Couldn't retry", it) }
        }
    }

    fun cancelSend(target: EventRef) {
        val c = conversation.value ?: return
        viewModelScope.launch {
            runCatching { c.cancelSend(target) }.onFailure { report("Couldn't cancel", it) }
        }
    }

    /**
     * Schedules [text] for [atMillis] (sends now if that's already passed).
     * [onDone] runs only on success, so the composer keeps the draft otherwise.
     */
    fun schedule(text: String, atMillis: Long, onDone: () -> Unit) {
        val s = session ?: return
        val id = roomId ?: return
        viewModelScope.launch {
            runCatching { s.scheduler.schedule(id, text, atMillis) }
                .onSuccess { onDone() }
                .onFailure { if (it !is CancellationException) report("Couldn't schedule", it) }
        }
    }

    fun toggleReaction(target: EventRef, key: String) {
        val c = conversation.value ?: return
        viewModelScope.launch {
            runCatching { c.toggleReaction(target, key) }.onFailure { report("Couldn't react", it) }
        }
    }

    fun delete(target: EventRef) {
        val c = conversation.value ?: return
        viewModelScope.launch {
            runCatching { c.redact(target) }.onFailure { report("Couldn't delete", it) }
        }
    }

    /** Copies a picked file into app storage (the SDK needs a path) and sends it. */
    fun sendAttachment(uri: Uri) {
        val c = conversation.value ?: return
        viewModelScope.launch {
            runCatching {
                val upload = withContext(Dispatchers.IO) { copyForUpload(uri) }
                c.sendAttachment(upload.file, upload.mimetype, width = upload.width, height = upload.height)
            }.onFailure { report("Couldn't send attachment", it) }
        }
    }

    fun dismissError() {
        _error.value = null
    }

    private fun report(what: String, t: Throwable) {
        _error.value = "$what: ${t.message ?: t}"
    }

    private class Upload(val file: File, val mimetype: String?, val width: Int?, val height: Int?)

    private fun copyForUpload(uri: Uri): Upload {
        val resolver = app.contentResolver
        val mimetype = resolver.getType(uri)
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "attachment"

        val dir = File(app.cacheDir, "uploads").apply { mkdirs() }
        pruneOldUploads(dir)
        // Own directory per upload so the original filename is kept and can't collide.
        val file = File(File(dir, UUID.randomUUID().toString()).apply { mkdirs() }, name.replace('/', '_'))
        resolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
            ?: error("Couldn't read the file")

        var width: Int? = null
        var height: Int? = null
        when {
            mimetype?.startsWith("image/") == true -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                width = bounds.outWidth.takeIf { it > 0 }
                height = bounds.outHeight.takeIf { it > 0 }
            }
            mimetype?.startsWith("video/") == true -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.path)
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                } catch (_: Exception) {
                    // Dimensions are optional; send without them.
                } finally {
                    retriever.release()
                }
            }
        }
        return Upload(file, mimetype, width, height)
    }

    /**
     * The SDK's send queue copies media into its own store when the upload is
     * queued, so our copies are only needed briefly. Clear day-old ones.
     */
    private fun pruneOldUploads(dir: File) {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    override fun onCleared() {
        closeConversation()
    }
}
