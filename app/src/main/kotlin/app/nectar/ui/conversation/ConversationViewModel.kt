package app.nectar.ui.conversation

import android.app.Application
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nectar.share.IncomingShare
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.core.matrix.scheduling.ScheduledMessage
import app.nectar.core.matrix.search.MessageTarget
import kotlin.coroutines.cancellation.CancellationException
import app.nectar.core.matrix.timeline.AttachmentsNotSent
import app.nectar.core.matrix.timeline.ConversationInfo
import app.nectar.core.matrix.timeline.OutgoingFile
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
import app.nectar.translation.AutoTranslateRooms
import app.nectar.translation.ChatTranslations
import app.nectar.translation.Languages
import app.nectar.translation.MessageTranslator
import app.nectar.ui.media.ImageOrientation
import app.nectar.ui.media.downloadToCache
import app.nectar.core.matrix.timeline.ReactionRules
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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

    /** The part of one room's history around a found message. */
    private class Focus(val target: MessageTarget, val timeline: ConversationTimeline)

    /** Null until the history around [focusTarget] is open. */
    private val focus = MutableStateFlow<Focus?>(null)
    private var focusing: Job? = null

    /** The photo or video open full screen. Here so that turning the phone doesn't close it. */
    var viewing by mutableStateOf<MessageBody.Attachment?>(null)

    /** What [open] was last asked for, so a configuration change doesn't go back to it. */
    private var requestedTarget: MessageTarget? = null

    /** Messages seen around a found one, by the room they're in, for replies and edits begun there. */
    private val focusedRooms = HashMap<EventRef, String>()

    private val _focusTarget = MutableStateFlow<MessageTarget?>(null)

    /**
     * The found message this chat is showing, with the history around it.
     * Null when it's showing the latest messages, as chats normally do.
     */
    val focusTarget: StateFlow<MessageTarget?> = _focusTarget.asStateFlow()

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

    /** The latest messages, whether or not they're what's on screen. */
    private val liveEntries: StateFlow<List<TimelineEntry>> = sources
        .map { s ->
            when (s.size) {
                0 -> emptyList()
                1 -> s[0].entries
                else -> MergedTimeline.merge(s)
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** [live] normally; while a found message is shown, [focused] of its history, or [opening] until that's open. */
    private fun <T> shown(live: StateFlow<T>, opening: T, focused: (Focus) -> Flow<T>): StateFlow<T> =
        combine(_focusTarget, focus) { target, f -> (target != null) to f }
            .distinctUntilChanged()
            .flatMapLatest { (focusing, f) ->
                when {
                    !focusing -> live
                    f == null -> flowOf(opening)
                    else -> focused(f)
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, live.value)

    /** What's on screen, oldest first. */
    val entries: StateFlow<List<TimelineEntry>> = shown(liveEntries, emptyList()) { f ->
        combine(f.timeline.entries, parts) { list, ps ->
            // As MergedTimeline does, so actions find the right room.
            val network = ps.firstOrNull { it.roomId == f.target.roomId }?.network
            if (ps.size < 2) list else list.map { if (it is TimelineEntry.Message) it.copy(roomId = f.target.roomId, network = network) else it }
        }
    }

    /** True once the timeline is open and the composer can send. */
    val ready: StateFlow<Boolean> = parts
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val info: StateFlow<ConversationInfo?> = combine(
        parts.flatMapLatest { ps -> ps.firstOrNull()?.timeline?.info ?: flowOf(null) },
        person,
        isMerged,
    ) { primary, p, merged ->
        when {
            primary == null || p == null -> primary
            merged -> primary.copy(name = p.name, avatarUrl = p.avatarUrl ?: primary.avatarUrl, isDirect = true)
            else -> primary.copy(name = p.customName ?: primary.name)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val paginating: StateFlow<Boolean> = shown(
        parts
            .flatMapLatest { ps -> if (ps.isEmpty()) flowOf(false) else combine(ps.map { it.timeline.paginating }) { a -> a.any { it } } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false),
        opening = true,
    ) { it.timeline.paginating }

    val reachedStart: StateFlow<Boolean> = shown(
        sources
            .map { s -> s.isNotEmpty() && s.all { it.reachedStart } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false),
        opening = false,
    ) { it.timeline.reachedStart }

    private val live = MutableStateFlow(true)

    /** Whether the newest message is loaded; false only in the history around a found message. */
    val reachedEnd: StateFlow<Boolean> = shown(live, opening = false) { it.timeline.reachedEnd }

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
    val sendRoom: StateFlow<ComposerTarget?> = combine(parts, chosenRoom, liveEntries) { ps, chosen, list ->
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

    /** The live part of the room holding the message [ref]; the primary one for plain chats. */
    private fun partOf(ref: EventRef): Part? {
        val ps = parts.value
        if (ps.size < 2) return ps.firstOrNull()
        val roomId = entries.value.firstOrNull { it is TimelineEntry.Message && it.id == ref }
            ?.let { (it as TimelineEntry.Message).roomId } ?: focusedRooms[ref]
        return ps.firstOrNull { it.roomId == roomId } ?: ps.first()
    }

    /** The timeline showing the message [ref], to act on it. */
    private fun timelineOf(ref: EventRef): ConversationTimeline? = focus.value?.timeline ?: partOf(ref)?.timeline

    /** The part a reply to [eventId] must go to (replies can't cross rooms), else where new messages go. */
    private fun partFor(replyTo: String?): Part? =
        if (replyTo != null) partOf(EventRef.Remote(replyTo)) else sendPart()

    private val prefs = AppPrefs.get(app)
    private val previews = java.util.concurrent.ConcurrentHashMap<String, LinkPreview>()

    private val openRoom = MutableStateFlow<Pair<MatrixSession, String>?>(null)

    private val _threadRoot = MutableStateFlow<String?>(null)

    /** The message whose thread this shows, and writes into; null for a whole chat. */
    val threadRoot: StateFlow<String?> = _threadRoot.asStateFlow()

    /** Translations of this chat's messages, asked for or automatic. */
    val translations = ChatTranslations(
        viewModelScope,
        target = { prefs.state.value.translateTo ?: Languages.ofPhone(MessageTranslator.supported) },
        writesJapanese = { sender ->
            entries.value.any {
                it is TimelineEntry.Message && it.senderId == sender &&
                    (it.body as? MessageBody.Text)?.let { t -> Languages.fromScript(t.body) } == "ja"
            }
        },
        onError = ::report,
    )

    /** Whether messages here are translated as they come on screen. A linked contact's networks go together. */
    val autoTranslate: StateFlow<Boolean> = combine(AutoTranslateRooms.state(app), openRoom, person) { on, open, who ->
        roomsOf(open, who?.roomIds.orEmpty()).any { it in on }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setAutoTranslate(on: Boolean) = AutoTranslateRooms.set(app, roomsOf(openRoom.value, person.value?.roomIds.orEmpty()), on)

    init {
        viewModelScope.launch {
            autoTranslate.collect { on -> if (!on) translations.autoOff() }
        }
        viewModelScope.launch {
            // What's there is in the old language.
            prefs.state.map { it.translateTo }.distinctUntilChanged().drop(1).collect { translations.clear() }
        }
    }

    /** Messages scheduled in this chat (on any of its networks), soonest first. */
    val scheduled: StateFlow<List<ScheduledMessage>> = combine(openRoom, parts, _threadRoot) { open, ps, thread -> open.takeIf { thread == null } to ps.map { it.roomId } }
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
     *
     * With [target], shows the history around that message until [leaveFocus].
     * With [thread], shows only the thread under that message, in this one room.
     */
    fun open(session: MatrixSession, roomId: String, target: MessageTarget? = null, thread: String? = null) {
        if (this.session === session && this.roomId == roomId && _threadRoot.value == thread) {
            if (target != requestedTarget) {
                requestedTarget = target
                focusOn(session, target)
            }
            return
        }
        closeConversation()
        requestedTarget = target
        focusOn(session, target)
        useFilesOf(session)
        this.session = session
        this.roomId = roomId
        _threadRoot.value = thread
        openRoom.value = session to roomId
        opening = viewModelScope.launch {
            combine(session.contacts.state, prefs.state) { contacts, p ->
                val who = if (p.mergeContactsInChatList) contacts.personForRoom(roomId) else null
                who to if (thread != null) listOf(roomId) else listOf(roomId) + (who?.roomIds.orEmpty() - roomId)
            }
                .distinctUntilChanged { a, b -> a.second == b.second && a.first?.name == b.first?.name && a.first?.avatarUrl == b.first?.avatarUrl }
                .collect { (who, rooms) ->
                    person.value = who
                    reconcile(session, rooms, who, thread)
                }
        }
    }

    /** Opens timelines for [rooms] that aren't open yet and closes the rest. */
    private suspend fun reconcile(session: MatrixSession, rooms: List<String>, who: Person?, thread: String?) {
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
                val timeline = if (thread != null) session.openThread(id, thread) else session.openConversation(id)
                // Fill the first screen; the list asks for more as you scroll up.
                timeline.paginateBackwards()
                next += Part(id, network, timeline)
            } catch (e: CancellationException) {
                next.forEach { p -> if (current[p.roomId] == null) p.timeline.close() }
                throw e
            } catch (e: Exception) {
                // The opened room itself must work; a linked one failing just leaves it out.
                if (i == 0) _error.value = "Couldn't open this ${if (thread != null) "thread" else "chat"}: ${e.message ?: e}"
            }
        }
        val keep = next.mapTo(HashSet()) { it.roomId }
        current.values.filter { it.roomId !in keep }.forEach { it.timeline.close() }
        parts.value = next
    }

    private fun focusOn(session: MatrixSession, target: MessageTarget?) {
        leaveFocus()
        if (target == null) return
        _focusTarget.value = target
        focusing = viewModelScope.launch {
            try {
                focus.value = Focus(target, session.openConversation(target.roomId, target.eventId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline, or the server no longer has it: the chat itself still works.
                _focusTarget.value = null
                report("Couldn't go to that message", e)
            }
        }
    }

    /** Goes from the history around a found message to the latest messages. */
    fun leaveFocus() {
        focusing?.cancel()
        focusing = null
        _focusTarget.value = null
        val left = focus.value ?: return
        focus.value = null
        left.timeline.entries.value.forEach { if (it is TimelineEntry.Message) focusedRooms[it.id] = left.target.roomId }
        left.timeline.close()
    }

    fun closeConversation() {
        viewing = null
        leaveFocus()
        focusedRooms.clear()
        translations.clear()
        requestedTarget = null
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
        _threadRoot.value = null
    }

    /** Loads newer messages below the history around a found message. */
    fun loadNewer() {
        focus.value?.timeline?.paginateForwards()
    }

    fun loadOlder() {
        if (_focusTarget.value != null) {
            focus.value?.timeline?.paginateBackwards()
            return
        }
        val ps = parts.value
        if (ps.size < 2) {
            ps.firstOrNull()?.timeline?.paginateBackwards()
            return
        }
        // Only the rooms holding the merged view back need more history.
        val rooms = MergedTimeline.roomsToPaginate(sources.value)
        ps.filter { it.roomId in rooms }.forEach { it.timeline.paginateBackwards() }
    }

    /** Whether a thread started at [message] arrives as one on its network. */
    suspend fun canStartThreads(message: TimelineEntry.Message): Boolean = partOf(message.id)?.timeline?.canStartThreads() == true

    fun markAsRead() {
        // Reading old messages doesn't mean you've seen the new ones.
        if (_focusTarget.value != null) return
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

    /**
     * The people you can mention in this chat. None in a merged one: that's one
     * person, with a different account on each network.
     */
    fun mentionCandidates(): Flow<List<MentionCandidate>> =
        (parts.value.singleOrNull()?.timeline?.mentionCandidates() ?: flowOf(emptyList())).catch { e ->
            report("Couldn't load who's in this chat", e)
            emit(emptyList())
        }

    /** Fetches the message [message] quotes, from the room they're both in. */
    fun loadReplyDetails(message: TimelineEntry.Message) {
        val quoted = message.inReplyTo?.eventId ?: return
        val timeline = focus.value?.timeline
            ?: parts.value.let { ps -> ps.firstOrNull { it.roomId == message.roomId } ?: ps.firstOrNull() }?.timeline
        timeline?.loadReplyDetails(quoted)
    }

    /**
     * Link preview for [url] in [message] from the homeserver, cached for this
     * screen. Null if there's none, or it's turned off for this kind of chat.
     */
    suspend fun linkPreview(message: TimelineEntry.Message, url: String): LinkPreview? {
        val choice = prefs.state.value
        if (!choice.showLinkPreviews) return null
        if (!choice.previewsInEncryptedChats && inEncryptedChat(message)) return null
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

    /** True unless the chat is known not to be encrypted. */
    private suspend fun inEncryptedChat(message: TimelineEntry.Message): Boolean {
        val roomId = message.roomId ?: partOf(message.id)?.roomId ?: return true
        return session?.isEncrypted(roomId) ?: true
    }

    /** Edits your own message. */
    fun edit(target: EventRef, message: MentionText, onFailed: () -> Unit) {
        val c = timelineOf(target) ?: return
        viewModelScope.launch {
            runCatching { c.edit(target, message.text, message.mentions) }.onFailure {
                onFailed()
                report("Couldn't edit", it)
            }
        }
    }

    /** Downloads an attachment into the cache so it can be shared or opened. */
    suspend fun downloadToCache(media: MediaRef, filename: String): File = withContext(Dispatchers.IO) {
        val s = session ?: error("Not signed in")
        val dir = File(app.cacheDir, "shared").apply { mkdirs() }
        pruneOldUploads(dir)
        downloadToCache(app, s.media, media, filename)
    }

    /**
     * Queues [message]. Returns false (and sends nothing) if the chat isn't open
     * yet; [onFailed] runs if queueing fails, to restore the draft.
     */
    fun send(message: MentionText, replyTo: String? = null, onFailed: () -> Unit): Boolean {
        val c = partFor(replyTo)?.timeline ?: return false
        leaveFocus()
        viewModelScope.launch {
            c.setTyping(false)
            runCatching {
                if (replyTo != null) c.reply(message.text, replyTo, message.mentions) else c.sendText(message.text, message.mentions)
            }.onFailure {
                onFailed()
                report("Couldn't send", it)
            }
        }
        return true
    }

    /** Shares a location (your own position, or a dropped pin). */
    fun sendLocation(point: GeoPoint, isSenderLocation: Boolean, description: String?, replyTo: String? = null) {
        val c = partFor(replyTo)?.timeline ?: return
        leaveFocus()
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
                .onSuccess {
                    onDone()
                    leaveFocus()
                }
                .onFailure { report("Couldn't start poll", it) }
        }
    }

    fun vote(poll: EventRef, answerIds: List<String>) {
        val id = (poll as? EventRef.Remote)?.eventId ?: return
        val c = timelineOf(poll) ?: return
        viewModelScope.launch {
            runCatching { c.vote(id, answerIds) }.onFailure { report("Couldn't vote", it) }
        }
    }

    fun endPoll(poll: EventRef, question: String) {
        val id = (poll as? EventRef.Remote)?.eventId ?: return
        val c = timelineOf(poll) ?: return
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
        leaveFocus()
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
     * Schedules [message] for [atMillis] (sends now if that's already passed).
     * [onDone] runs only on success, so the composer keeps the draft otherwise.
     */
    fun schedule(message: MentionText, atMillis: Long, onDone: () -> Unit) {
        val s = session ?: return
        val id = sendPart()?.roomId ?: roomId ?: return
        viewModelScope.launch {
            runCatching { s.scheduler.schedule(id, message.text, atMillis, message.mentions) }
                .onSuccess { onDone() }
                .onFailure { if (it !is CancellationException) report("Couldn't schedule", it) }
        }
    }

    /** Which reactions reach the others in the room [target] is in. */
    suspend fun reactionRules(target: EventRef): ReactionRules = partOf(target)?.timeline?.reactionRules() ?: ReactionRules.ANY

    fun isMe(userId: String): Boolean = userId == session?.userId

    fun toggleReaction(target: EventRef, key: String) {
        val c = timelineOf(target) ?: return
        viewModelScope.launch {
            runCatching { c.toggleReaction(target, key) }.onFailure { report("Couldn't react", it) }
        }
    }

    /** Pins or unpins [message]; [onlyForYou] gets a line to show when other people won't see it. */
    fun setPinned(message: TimelineEntry.Message, pinned: Boolean, onlyForYou: (String) -> Unit) {
        val eventId = (message.id as? EventRef.Remote)?.eventId ?: return
        val c = timelineOf(message.id) ?: return
        viewModelScope.launch {
            runCatching { c.setPinned(eventId, pinned) }
                .onSuccess { reach -> reach.explain(pinned)?.let(onlyForYou) }
                .onFailure { if (it !is CancellationException) report(if (pinned) "Couldn't pin" else "Couldn't unpin", it) }
        }
    }

    fun delete(target: EventRef) {
        val c = timelineOf(target) ?: return
        viewModelScope.launch {
            runCatching { c.redact(target) }.onFailure { report("Couldn't delete", it) }
        }
    }

    /** Text shared from another app (or the caption of files that didn't send), by room, until that chat's composer takes it. */
    private val sharedTexts = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Text shared from another app for the open chat, to put in the composer. */
    val sharedText: StateFlow<String?> = combine(sharedTexts, openRoom, openRoomIds, _threadRoot) { texts, open, linked, thread ->
        boxesOf(open, linked, thread).firstNotNullOfOrNull { texts[it] }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun sharedTextTaken() {
        val rooms = boxesOf(openRoom.value, openRoomIds.value, _threadRoot.value)
        val taken = rooms.firstOrNull { it in sharedTexts.value } ?: return
        sharedTexts.update { it - taken }
    }

    /** The open chat's rooms. A linked contact's chat can open as any of theirs, so what waits is looked up in all. */
    private fun roomsOf(open: Pair<MatrixSession, String>?, linked: List<String>): Set<String> =
        if (open == null) emptySet() else linkedSetOf(open.second).apply { addAll(linked) }

    /** The message boxes of the open chat, by room; a thread has its own. */
    private fun boxesOf(open: Pair<MatrixSession, String>?, linked: List<String>, thread: String?): Set<String> = when {
        open == null -> emptySet()
        thread != null -> setOf(threadBox(open.second, thread))
        else -> roomsOf(open, linked)
    }

    private fun threadBox(room: String, thread: String) = "$room|$thread"

    /** Files waiting in each room's message box, by the room the chat was opened as. */
    private val pendingByRoom = MutableStateFlow<Map<String, List<PendingAttachment>>>(emptyMap())

    /** Files that go out with the next message in the open chat. Nothing is uploaded before that. */
    val pendingAttachments: StateFlow<List<PendingAttachment>> = combine(pendingByRoom, openRoom, openRoomIds, _threadRoot) { all, open, linked, thread ->
        boxesOf(open, linked, thread).flatMap { all[it].orEmpty() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private fun updatePending(room: String, change: (List<PendingAttachment>) -> List<PendingAttachment>) {
        pendingByRoom.update { all ->
            val next = change(all[room].orEmpty())
            if (next.isEmpty()) all - room else all + (room to next)
        }
    }

    private var filesSession: MatrixSession? = null

    /** Drops everything waiting when another account takes over, so it can't go out from that one. */
    private fun useFilesOf(session: MatrixSession) {
        if (filesSession === session) return
        filesSession = session
        val files = pendingByRoom.value.values.flatten().mapNotNull { it.file?.parentFile }
        pendingByRoom.value = emptyMap()
        sharedTexts.value = emptyMap()
        if (files.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { files.forEach { it.deleteRecursively() } }
    }

    /** Puts [share] in [roomId]'s message box: text to edit, files as attachments. Nothing is sent yet. */
    fun stageShare(session: MatrixSession, roomId: String, share: IncomingShare) {
        useFilesOf(session)
        share.text?.let { text -> sharedTexts.update { it + (roomId to text) } }
        if (!share.hasFiles) return
        val placeholders = share.fileTypes.map { PendingAttachment(UUID.randomUUID().toString(), mimetype = it) }
        updatePending(roomId) { it + placeholders }
        viewModelScope.launch {
            val ids = placeholders.mapTo(HashSet()) { it.id }
            runCatching {
                val files = share.files.await()
                if (files.size < placeholders.size) {
                    report("Couldn't add everything", IllegalStateException("${placeholders.size - files.size} of the shared files couldn't be read"))
                }
                val ready = withContext(Dispatchers.IO) { files.map { describe(it.file, it.mimetype) } }
                // Files that couldn't be read are skipped, so the lists may not line up: fill in order.
                val filled = placeholders.zip(ready) { p, r -> r.copy(id = p.id) }.associateBy { it.id }
                updatePending(roomId) { list -> list.mapNotNull { if (it.id in ids) filled[it.id] else it } }
            }.onFailure {
                updatePending(roomId) { list -> list.filter { it.id !in ids } }
                if (it is CancellationException) throw it
                report("Couldn't add what you shared", it)
            }
        }
    }

    /** Takes a waiting file back out of the message box. */
    fun removeAttachment(id: String) {
        val (room, waiting) = pendingByRoom.value.entries.firstOrNull { (_, list) -> list.any { it.id == id } } ?: return
        val removed = waiting.firstOrNull { it.id == id }
        updatePending(room) { list -> list.filter { it.id != id } }
        removed?.file?.let { file -> viewModelScope.launch(Dispatchers.IO) { file.parentFile?.deleteRecursively() } }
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

    /** Keyboard content being copied. Its read permission lasts only while something refers to it. */
    private val heldPermissions = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /**
     * Copies [uri] into the message box, where it waits for Send. [declaredType]
     * is what its source said it is, for keyboards whose files don't say;
     * [permission] is kept alive until the copy is done.
     */
    fun attach(uri: Uri, declaredType: String? = null, permission: Any? = null) {
        val room = openBox() ?: return
        val id = UUID.randomUUID().toString()
        permission?.let { heldPermissions[id] = it }
        addPending(room, id) { copyForUpload(uri, declaredType) }
    }

    /** The message box on screen: its room, as the chat was opened, and thread. Null if no chat is open. */
    fun openBox(): String? = roomId?.let { room -> _threadRoot.value?.let { threadBox(room, it) } ?: room }

    /**
     * Puts a photo or video from [CameraScreen] in the message box of the chat
     * that's open now, even if it's finished after another one opens. It waits
     * there for Send. Null if no chat is open.
     */
    fun captureTarget(): CaptureTarget? {
        val room = openBox() ?: return null
        val account = filesSession
        return { file, type ->
            if (filesSession === account) {
                addPending(room, UUID.randomUUID().toString()) {
                    pruneOldUploads(CameraFiles.dir(app))
                    describe(file, type)
                }
            }
        }
    }

    /** Shows a placeholder in [room]'s message box until [prepare] has the file ready. */
    private fun addPending(room: String, id: String, prepare: () -> PendingAttachment) {
        updatePending(room) { it + PendingAttachment(id) }
        viewModelScope.launch {
            try {
                val ready = withContext(Dispatchers.IO) { prepare() }.copy(id = id)
                updatePending(room) { list -> list.map { if (it.id == id) ready else it } }
            } catch (e: Exception) {
                updatePending(room) { list -> list.filter { it.id != id } }
                if (e is CancellationException) throw e
                report("Couldn't add attachment", e)
            } finally {
                heldPermissions.remove(id)
            }
        }
    }

    /**
     * Sends the waiting files, one message each; [caption] and the reply go on
     * the first. Returns false (and sends nothing) if the chat isn't open or a
     * file is still being copied. If one fails, it and the rest go back in the
     * box; if that includes the first, so does the caption, and [onFailed] runs
     * so the reply can be put back too.
     */
    fun sendAttachments(caption: MentionText, replyTo: String? = null, onFailed: () -> Unit): Boolean {
        val room = openBox() ?: return false
        val items = pendingAttachments.value
        val files = items.map { OutgoingFile(it.file ?: return false, it.mimetype, it.width, it.height) }
        if (files.isEmpty()) return false
        val c = partFor(replyTo)?.timeline ?: return false
        val account = filesSession
        leaveFocus()
        val ids = items.mapTo(HashSet()) { it.id }
        boxesOf(openRoom.value, openRoomIds.value, _threadRoot.value).forEach { r -> updatePending(r) { list -> list.filter { it.id !in ids } } }
        val message = caption.trimmed()
        val text = message.text
        viewModelScope.launch {
            runCatching {
                c.sendAttachments(files, text.ifEmpty { null }, replyTo, message.mentions)
                c.setTyping(false)
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                val sent = (failure as? AttachmentsNotSent)?.sent ?: 0
                if (filesSession === account) {
                    updatePending(room) { list -> items.drop(sent) + list }
                    if (sent == 0) {
                        if (text.isNotEmpty()) sharedTexts.update { it + (room to listOfNotNull(it[room], text).joinToString("\n")) }
                        onFailed()
                    }
                }
                report("Couldn't send attachment", failure)
            }
        }
        return true
    }

    fun dismissError() {
        _error.value = null
    }

    private fun report(what: String, t: Throwable) {
        _error.value = "$what: ${t.message ?: t}"
    }

    private fun copyForUpload(uri: Uri, declaredType: String?): PendingAttachment {
        val resolver = app.contentResolver
        val mimetype = resolver.getType(uri) ?: declaredType
        // Keyboards don't always offer a name.
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "attachment"

        val dir = File(app.cacheDir, "uploads").apply { mkdirs() }
        pruneOldUploads(dir)
        // Own directory per upload so the original filename is kept and can't collide.
        val file = File(File(dir, UUID.randomUUID().toString()).apply { mkdirs() }, name.replace('/', '_'))
        resolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
            ?: error("Couldn't read the file")
        val described = describe(file, mimetype)
        if ('.' in name) return described
        // Other apps and bridges often go by the extension.
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(described.mimetype) ?: return described
        val named = File(file.parentFile, "${file.name}.$extension")
        return if (file.renameTo(named)) described.copy(file = named) else described
    }

    /** [file] with its exact type and dimensions, so it previews at the right size. */
    private fun describe(file: File, declaredType: String?): PendingAttachment {
        var mimetype = declaredType
        var width: Int? = null
        var height: Int? = null
        when {
            declaredType?.startsWith("image/") == true -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                width = bounds.outWidth.takeIf { it > 0 }
                height = bounds.outHeight.takeIf { it > 0 }
                if (ImageOrientation.isSideways(ImageOrientation.read(bounds, file))) width = height.also { height = width }
                // Keyboards may say just "image/*", or "image/webp.wasticker" for a sticker.
                if (declaredType.endsWith("/*") || declaredType.endsWith(".wasticker")) mimetype = bounds.outMimeType ?: declaredType
            }
            declaredType?.startsWith("video/") == true -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.path)
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (rotation % 180 != 0) width = height.also { height = width }
                } catch (_: Exception) {
                    // Dimensions are optional; send without them.
                } finally {
                    retriever.release()
                }
            }
        }
        return PendingAttachment(UUID.randomUUID().toString(), file, mimetype, width, height)
    }

    /**
     * The SDK's send queue copies media into its own store when the upload is
     * queued, so our copies are only needed briefly. Clear day-old ones,
     * except any still waiting in a message box.
     */
    private fun pruneOldUploads(dir: File) {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        val waiting = pendingByRoom.value.values.flatten().mapNotNullTo(HashSet()) { it.file?.parentFile }
        dir.listFiles()?.filter { it.lastModified() < cutoff && it !in waiting }?.forEach { it.deleteRecursively() }
    }

    override fun onCleared() {
        closeConversation()
    }
}
