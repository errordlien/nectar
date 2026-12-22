package app.nectar.ui.conversation

import android.app.Application
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.nectar.share.IncomingShare
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.scheduling.ScheduledMessage
import kotlin.coroutines.cancellation.CancellationException
import app.nectar.core.matrix.timeline.ConversationInfo
import app.nectar.core.matrix.timeline.ConversationTimeline
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.voice.VoicePlayback
import app.nectar.voice.VoicePlayer
import app.nectar.voice.VoiceRecording
import app.nectar.core.matrix.timeline.GeoPoint
import app.nectar.core.matrix.timeline.MemberInfo
import app.nectar.core.matrix.media.MediaRef
import app.nectar.prefs.AppPrefs
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.timeline.MergedTimeline
import app.nectar.core.matrix.timeline.TimelineSource
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A network a merged chat can send on. */
data class SendOption(val roomId: String, val network: Network)

/** Where the composer sends; [automatic] when it follows the conversation rather than a pick. */
data class ComposerTarget(val roomId: String, val network: Network, val automatic: Boolean)

/**
 * Holds the open conversation across configuration changes. Owns the
 * [ConversationTimeline]: opening another room or going back closes it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationViewModel(private val app: Application) : ViewModel() {

    private var session: MatrixSession? = null
    private var roomId: String? = null
    private var opening: Job? = null

    /**
     * One room's live timeline. A plain chat has one; a linked contact has one
     * per network, all shown as a single merged conversation.
     */
    private class Part(val roomId: String, val network: Network?, val timeline: ConversationTimeline)

    private val parts = MutableStateFlow<List<Part>>(emptyList())
    private val person = MutableStateFlow<Person?>(null)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val sources: StateFlow<List<TimelineSource>> = parts
        .flatMapLatest { ps ->
            if (ps.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(
                    ps.map { p ->
                        combine(p.timeline.entries, p.timeline.reachedStart) { entries, start ->
                            TimelineSource(p.roomId, p.network, entries, start)
                        }
                    },
                ) { it.toList() }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Every room shown in this chat (more than one for a linked contact). */
    val openRoomIds: StateFlow<List<String>> = parts
        .map { ps -> ps.map { it.roomId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True when this chat shows several networks of one person. */
    val isMerged: StateFlow<Boolean> = parts
        .map { it.size > 1 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val entries: StateFlow<List<TimelineEntry>> = sources
        .map { s ->
            when (s.size) {
                0 -> emptyList()
                1 -> s[0].entries
                else -> MergedTimeline.merge(s)
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True once the timeline is open and the composer can send. */
    val ready: StateFlow<Boolean> = parts
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val info: StateFlow<ConversationInfo?> = combine(
        parts.flatMapLatest { ps -> ps.firstOrNull()?.timeline?.info ?: flowOf(null) },
        person,
        isMerged,
    ) { primary, p, merged ->
        if (primary != null && p != null && merged) {
            primary.copy(name = p.name, avatarUrl = p.avatarUrl ?: primary.avatarUrl, isDirect = true)
        } else {
            primary
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val paginating: StateFlow<Boolean> = parts
        .flatMapLatest { ps -> if (ps.isEmpty()) flowOf(false) else combine(ps.map { it.timeline.paginating }) { a -> a.any { it } } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val reachedStart: StateFlow<Boolean> = sources
        .map { s -> s.isNotEmpty() && s.all { it.reachedStart } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Other people typing in the open chat (on any of its networks). */
    val typing: StateFlow<List<MemberInfo>> = parts
        .flatMapLatest { ps ->
            if (ps.isEmpty()) flowOf(emptyList()) else combine(ps.map { it.timeline.typing }) { a -> a.flatMap { it }.distinctBy { it.userId } }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The networks a merged chat can send on; empty for a plain chat. */
    val sendOptions: StateFlow<List<SendOption>> = parts
        .map { ps -> if (ps.size > 1) ps.map { SendOption(it.roomId, it.network ?: Network.Matrix) } else emptyList() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The network the user picked by hand; null follows the conversation. */
    private val chosenRoom = MutableStateFlow<String?>(null)

    /**
     * Where a new (non-reply) message goes: the network you picked, else the
     * one they last wrote on. Replies always go to the replied-to message's room.
     */
    val sendRoom: StateFlow<ComposerTarget?> = combine(parts, chosenRoom, entries) { ps, chosen, list ->
        if (ps.size < 2) return@combine null
        val picked = chosen?.takeIf { c -> ps.any { it.roomId == c } }
        val room = picked ?: MergedTimeline.defaultSendRoom(list) ?: ps.first().roomId
        ComposerTarget(room, ps.firstOrNull { it.roomId == room }?.network ?: Network.Matrix, automatic = picked == null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Picks the network to send on; null goes back to following the conversation. */
    fun chooseSendRoom(roomId: String?) {
        chosenRoom.value = roomId
    }

    /** The part new messages go to. */
    private fun sendPart(): Part? {
        val ps = parts.value
        if (ps.size < 2) return ps.firstOrNull()
        val room = sendRoom.value?.roomId
        return ps.firstOrNull { it.roomId == room } ?: ps.first()
    }

    /** The part holding the message [ref]; the primary one for plain chats. */
    private fun partOf(ref: EventRef): Part? {
        val ps = parts.value
        if (ps.size < 2) return ps.firstOrNull()
        val roomId = entries.value.firstOrNull { it is TimelineEntry.Message && it.id == ref }
            ?.let { (it as TimelineEntry.Message).roomId }
        return ps.firstOrNull { it.roomId == roomId } ?: ps.first()
    }

    /** The part a reply to [eventId] must go to (replies can't cross rooms), else where new messages go. */
    private fun partFor(replyTo: String?): Part? =
        if (replyTo != null) partOf(EventRef.Remote(replyTo)) else sendPart()

    private val prefs = AppPrefs.get(app)
    private val previews = java.util.concurrent.ConcurrentHashMap<String, LinkPreview>()

    private val openRoom = MutableStateFlow<Pair<MatrixSession, String>?>(null)

    /** Messages scheduled in this chat (on any of its networks), soonest first. */
    val scheduled: StateFlow<List<ScheduledMessage>> = combine(openRoom, parts) { open, ps -> open to ps.map { it.roomId } }
        .flatMapLatest { (open, rooms) ->
            open?.let { (s, id) ->
                val ids = rooms.toSet() + id
                s.scheduler.messages.map { all -> all.filter { it.roomId in ids } }
            } ?: flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Shows [roomId]; a no-op if it's already open on this [session]. If the
     * room belongs to a linked contact, every room with that person opens
     * with it and they show as one conversation. Linking or unlinking while
     * it's open adds or drops rooms live.
     */
    fun open(session: MatrixSession, roomId: String) {
        if (this.session === session && this.roomId == roomId) return
        closeConversation()
        this.session = session
        this.roomId = roomId
        openRoom.value = session to roomId
        opening = viewModelScope.launch {
            combine(session.contacts.state, prefs.state) { contacts, p ->
                val who = if (p.mergeContactsInChatList) contacts.personForRoom(roomId) else null
                who to (listOf(roomId) + (who?.roomIds.orEmpty() - roomId))
            }
                .distinctUntilChanged { a, b -> a.second == b.second && a.first?.name == b.first?.name && a.first?.avatarUrl == b.first?.avatarUrl }
                .collect { (who, rooms) ->
                    person.value = who
                    reconcile(session, rooms, who)
                }
        }
    }

    /** Opens timelines for [rooms] that aren't open yet and closes the rest. */
    private suspend fun reconcile(session: MatrixSession, rooms: List<String>, who: Person?) {
        val current = parts.value.associateBy { it.roomId }
        val next = ArrayList<Part>(rooms.size)
        rooms.forEachIndexed { i, id ->
            val network = who?.identities?.firstOrNull { id in it.roomIds }?.network
            val existing = current[id]
            if (existing != null) {
                next += if (existing.network == network) existing else Part(id, network, existing.timeline)
                return@forEachIndexed
            }
            try {
                val timeline = session.openConversation(id)
                // Fill the first screen; the list asks for more as you scroll up.
                timeline.paginateBackwards()
                next += Part(id, network, timeline)
            } catch (e: CancellationException) {
                next.forEach { p -> if (current[p.roomId] == null) p.timeline.close() }
                throw e
            } catch (e: Exception) {
                // The opened room itself must work; a linked one failing just leaves it out.
                if (i == 0) _error.value = "Couldn't open this chat: ${e.message ?: e}"
            }
        }
        val keep = next.mapTo(HashSet()) { it.roomId }
        current.values.filter { it.roomId !in keep }.forEach { it.timeline.close() }
        parts.value = next
    }

    fun closeConversation() {
        voicePlayer.stop()
        opening?.cancel()
        opening = null
        parts.value.forEach { it.timeline.close() }
        parts.value = emptyList()
        person.value = null
        chosenRoom.value = null
        session = null
        roomId = null
        openRoom.value = null
    }

    fun loadOlder() {
        val ps = parts.value
        if (ps.size < 2) {
            ps.firstOrNull()?.timeline?.paginateBackwards()
            return
        }
        // Only the rooms holding the merged view back need more history.
        val rooms = MergedTimeline.roomsToPaginate(sources.value)
        ps.filter { it.roomId in rooms }.forEach { it.timeline.paginateBackwards() }
    }

    fun markAsRead() {
        val ps = parts.value
        if (ps.isEmpty()) return
        val public = prefs.state.value.sendReadReceipts
        viewModelScope.launch { ps.forEach { it.timeline.markAsRead(public = public) } }
    }

    /** Sends typing notices (on the network you're writing on), unless the user turned them off. */
    fun setTyping(typing: Boolean) {
        val c = sendPart()?.timeline ?: return
        if (typing && !prefs.state.value.sendTypingNotifications) return
        viewModelScope.launch { c.setTyping(typing) }
    }

    suspend fun member(userId: String): MemberInfo {
        val ps = parts.value
        var fallback: MemberInfo? = null
        for (p in ps) {
            val m = p.timeline.member(userId)
            if (m.displayName != null || ps.size == 1) return m
            fallback = fallback ?: m
        }
        return fallback ?: MemberInfo(userId, null, null)
    }

    fun loadReplyDetails(eventId: String) {
        val ps = parts.value
        if (ps.isEmpty()) return
        // The reply lives in the same room as the message quoting it.
        val roomId = entries.value.firstOrNull { it is TimelineEntry.Message && it.inReplyTo?.eventId == eventId }
            ?.let { (it as TimelineEntry.Message).roomId }
        val targets = ps.filter { it.roomId == roomId }.ifEmpty { ps.take(1) }
        viewModelScope.launch { targets.forEach { it.timeline.loadReplyDetails(eventId) } }
    }

    /** Link preview for [url] from the homeserver, cached for this screen. Null if none or turned off. */
    suspend fun linkPreview(url: String): LinkPreview? {
        if (!prefs.state.value.showLinkPreviews) return null
        previews[url]?.let { return it.takeIf { p -> !p.isEmpty } }
        val s = session ?: return null
        val preview = try {
            s.urlPreview(url)?.let { LinkPreview.parse(url, it) } ?: LinkPreview(url, null, null, null, null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            LinkPreview(url, null, null, null, null)
        }
        previews[url] = preview
        return preview.takeIf { !it.isEmpty }
    }

    /** Edits your own message. */
    fun edit(target: EventRef, text: String, onFailed: (String) -> Unit) {
        val c = partOf(target)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.edit(target, text) }.onFailure {
                onFailed(text)
                report("Couldn't edit", it)
            }
        }
    }

    /** Downloads an attachment into the cache so it can be shared or opened. */
    suspend fun downloadToCache(media: MediaRef, filename: String): File = withContext(Dispatchers.IO) {
        val s = session ?: error("Not signed in")
        val dir = File(app.cacheDir, "shared").apply { mkdirs() }
        pruneOldUploads(dir)
        val file = File(File(dir, UUID.randomUUID().toString()).apply { mkdirs() }, filename.replace('/', '_').ifBlank { "file" })
        file.writeBytes(s.media.content(media))
        file
    }

    /**
     * Queues [text]. Returns false (and sends nothing) if the chat isn't open
     * yet; [onFailed] gets the text back if queueing fails, to restore the draft.
     */
    fun send(text: String, replyTo: String? = null, onFailed: (String) -> Unit): Boolean {
        val c = partFor(replyTo)?.timeline ?: return false
        viewModelScope.launch {
            c.setTyping(false)
            runCatching { if (replyTo != null) c.reply(text, replyTo) else c.sendText(text) }.onFailure {
                onFailed(text)
                report("Couldn't send", it)
            }
        }
        return true
    }

    /** Shares a location (your own position, or a dropped pin). */
    fun sendLocation(point: GeoPoint, isSenderLocation: Boolean, description: String?, replyTo: String? = null) {
        val c = partFor(replyTo)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.sendLocation(point, description, isSenderLocation, replyTo) }
                .onFailure { report("Couldn't send location", it) }
        }
    }

    /** Starts a poll; [onDone] runs only if it was queued, so the dialog keeps its input otherwise. */
    fun createPoll(question: String, answers: List<String>, multipleChoice: Boolean, anonymous: Boolean, onDone: () -> Unit) {
        val c = sendPart()?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.createPoll(question, answers, if (multipleChoice) answers.size else 1, anonymous) }
                .onSuccess { onDone() }
                .onFailure { report("Couldn't start poll", it) }
        }
    }

    fun vote(poll: EventRef, answerIds: List<String>) {
        val id = (poll as? EventRef.Remote)?.eventId ?: return
        val c = partOf(poll)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.vote(id, answerIds) }.onFailure { report("Couldn't vote", it) }
        }
    }

    fun endPoll(poll: EventRef, question: String) {
        val id = (poll as? EventRef.Remote)?.eventId ?: return
        val c = partOf(poll)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.endPoll(id, question) }.onFailure { report("Couldn't end poll", it) }
        }
    }

    private val voicePlayer = VoicePlayer(viewModelScope)
    private val voiceFiles = java.util.concurrent.ConcurrentHashMap<String, File>()

    /** The voice message playing (or paused) in this chat, if any. */
    val voicePlayback: StateFlow<VoicePlayback?> = voicePlayer.state

    /** Play/pause the voice message at timeline [key]. */
    fun toggleVoice(key: String, body: MessageBody.Voice) {
        val now = voicePlayer.state.value
        if (voicePlayer.has(key)) {
            if (now?.isPlaying == true) voicePlayer.pause() else voicePlayer.resume()
            return
        }
        playVoice(key, body, 0f)
    }

    /** Jump to [fraction] of the way through; starts it if it isn't loaded. */
    fun seekVoice(key: String, body: MessageBody.Voice, fraction: Float) {
        if (voicePlayer.has(key)) voicePlayer.seek(fraction) else playVoice(key, body, fraction)
    }

    private fun playVoice(key: String, body: MessageBody.Voice, fraction: Float) {
        voicePlayer.markLoading(key)
        viewModelScope.launch {
            runCatching {
                val file = voiceFiles[body.media.value]?.takeIf { it.exists() }
                    ?: downloadToCache(body.media, body.filename.ifBlank { "voice.ogg" }).also { voiceFiles[body.media.value] = it }
                if (voicePlayer.state.value?.key == key) voicePlayer.play(key, file, fraction)
            }.onFailure {
                voicePlayer.stop()
                if (it !is CancellationException) report("Couldn't play voice message", it)
            }
        }
    }

    /** Sends a finished recording. */
    fun sendVoice(recording: VoiceRecording, replyTo: String? = null) {
        val c = partFor(replyTo)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.sendVoice(recording.file, recording.mimetype, recording.durationMillis, recording.waveform, replyTo) }
                .onFailure { report("Couldn't send voice message", it) }
        }
    }

    fun retrySend(target: EventRef) {
        val c = partOf(target)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.retrySend(target) }.onFailure { report("Couldn't retry", it) }
        }
    }

    fun cancelSend(target: EventRef) {
        val c = partOf(target)?.timeline ?: return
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
        val id = sendPart()?.roomId ?: roomId ?: return
        viewModelScope.launch {
            runCatching { s.scheduler.schedule(id, text, atMillis) }
                .onSuccess { onDone() }
                .onFailure { if (it !is CancellationException) report("Couldn't schedule", it) }
        }
    }

    fun toggleReaction(target: EventRef, key: String) {
        val c = partOf(target)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.toggleReaction(target, key) }.onFailure { report("Couldn't react", it) }
        }
    }

    fun delete(target: EventRef) {
        val c = partOf(target)?.timeline ?: return
        viewModelScope.launch {
            runCatching { c.redact(target) }.onFailure { report("Couldn't delete", it) }
        }
    }

    private val _stagedShare = MutableStateFlow<Pair<String, IncomingShare>?>(null)

    /**
     * Something shared from another app, waiting in this chat for you to send
     * it (files) or edit it in the composer (text). Null in other chats.
     */
    val stagedShare: StateFlow<IncomingShare?> = combine(_stagedShare, openRoom) { staged, open ->
        staged?.takeIf { it.first == open?.second }?.second
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Holds [share] for [roomId] until it's sent or discarded; replaces (and discards) an older one. */
    fun stageShare(roomId: String, share: IncomingShare) {
        _stagedShare.value?.second?.takeIf { it !== share }?.discard()
        _stagedShare.value = roomId to share
    }

    /** The composer took the shared text; only files (if any) stay staged. */
    fun sharedTextTaken() {
        val (roomId, share) = _stagedShare.value ?: return
        _stagedShare.value = if (share.hasFiles) roomId to IncomingShare(null, share.fileTypes, share.files, share.roomId) else null
    }

    /**
     * Forwards [entry] to [roomId] as your own message: text as text, files
     * downloaded and uploaded again, voice as voice, location as location,
     * a poll as a fresh poll. Runs in the background; errors show here.
     */
    fun forward(entry: TimelineEntry.Message, roomId: String) {
        val s = session ?: return
        viewModelScope.launch {
            runCatching {
                val target = s.openConversation(roomId)
                try {
                    target.forward(entry.body, s.media::content, File(app.cacheDir, "shared").apply { mkdirs() })
                    // The send queue owns the upload now; give it a moment before dropping this timeline.
                    delay(5_000)
                } finally {
                    target.close()
                }
            }.onFailure { if (it !is CancellationException) report("Couldn't forward", it) }
        }
    }

    fun discardShare() {
        _stagedShare.value?.second?.discard()
        _stagedShare.value = null
    }

    /** Sends the staged files, one message each, to wherever new messages go in this chat. */
    fun sendShare() {
        val share = _stagedShare.value?.second ?: return
        val c = sendPart()?.timeline ?: return
        _stagedShare.value = null
        viewModelScope.launch {
            runCatching {
                val files = share.files.await()
                if (files.size < share.fileTypes.size) report("Couldn't send", IllegalStateException("${share.fileTypes.size - files.size} of the shared files couldn't be read"))
                for (shared in files) {
                    val upload = withContext(Dispatchers.IO) { describe(shared.file, shared.mimetype) }
                    c.sendAttachment(upload.file, upload.mimetype, width = upload.width, height = upload.height, inReplyTo = null)
                }
            }.onFailure { report("Couldn't send what you shared", it) }
        }
    }

    /** Copies a picked file into app storage (the SDK needs a path) and sends it. */
    fun sendAttachment(uri: Uri, replyTo: String? = null) {
        val c = partFor(replyTo)?.timeline ?: return
        viewModelScope.launch {
            runCatching {
                val upload = withContext(Dispatchers.IO) { copyForUpload(uri) }
                c.sendAttachment(upload.file, upload.mimetype, width = upload.width, height = upload.height, inReplyTo = replyTo)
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
        return describe(file, mimetype)
    }

    /** Image and video dimensions for [file], so it previews at the right size. */
    private fun describe(file: File, mimetype: String?): Upload {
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
