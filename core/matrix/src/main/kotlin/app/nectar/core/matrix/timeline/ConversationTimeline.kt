package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.util.AnimatedImages
import app.nectar.core.matrix.util.DeferredClose
import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.looksLikeBridgeBot
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.mentions.EVERYONE
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionSpan
import app.nectar.core.matrix.mentions.MentionText
import app.nectar.core.matrix.mentions.Mentions as MentionReader
import app.nectar.core.matrix.pins.PinNotices
import app.nectar.core.matrix.pins.PinRecords
import app.nectar.core.matrix.pins.RoomPins
import app.nectar.core.matrix.rooms.RoomMember
import app.nectar.core.matrix.rooms.allMembers
import app.nectar.core.matrix.util.apply
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.AssetType
import org.matrix.rustcomponents.sdk.AudioInfo
import org.matrix.rustcomponents.sdk.EditedContent
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.TypingNotificationsListener
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.FormattedBody
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.Mentions
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.PaginationStatusListener
import org.matrix.rustcomponents.sdk.PollKind
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomInfoListener
import org.matrix.rustcomponents.sdk.RoomMessageEventContentWithoutRelation
import org.matrix.rustcomponents.sdk.SendTarget
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineListener
import org.matrix.rustcomponents.sdk.UploadParameters
import org.matrix.rustcomponents.sdk.UploadSource
import org.matrix.rustcomponents.sdk.VideoInfo
import org.matrix.rustcomponents.sdk.messageEventContentFromMarkdown
import uniffi.matrix_sdk.PaginationStatus

/** A room member's name and avatar. */
data class MemberInfo(val userId: String, val displayName: String?, val avatarUrl: String?) {
    val name: String get() = displayName?.takeIf { it.isNotBlank() } ?: userId
}

/** Header details for an open conversation. */
data class ConversationInfo(
    val roomId: String,
    val name: String,
    val avatarUrl: String?,
    val isDirect: Boolean,
    val memberCount: Long,
    /** Messages pinned for everyone, whether or not they're loaded. */
    val pinnedEventIds: List<String> = emptyList(),
    /** You're allowed to pin for everyone here. */
    val canPin: Boolean = false,
    /** The network this room is bridged to; null for plain Matrix. */
    val network: Network? = null,
)

/** Who sees a change to a pin. */
enum class PinReach {
    Everyone,

    /** You, on all your devices: it's kept in your account, not in the chat. */
    OnlyYou;

    /** What to say after pinning or unpinning, if it isn't what people would expect. */
    fun explain(pinned: Boolean): String? = when (this) {
        Everyone -> null
        OnlyYou -> "${if (pinned) "Pinned" else "Unpinned"} for you in Nectar. It doesn't change for anyone else."
    }
}

/** Thrown when unpinning a message somebody pinned for everyone, without the right to. */
class PinNotAllowed : Exception("you don't have permission in this chat")

/**
 * A live view of one room's timeline: the items, back-pagination, and the
 * actions the composer needs. Wraps the SDK [Timeline]; close it when the
 * screen goes away.
 *
 * Sending goes through the SDK's send queue, so a message shows up straight
 * away as a local echo ([SendState.Sending]) and survives going offline.
 * Send-later will add a scheduled path next to [sendText] rather than
 * replacing it.
 */
class ConversationTimeline internal constructor(
    private val room: Room,
    private val timeline: Timeline,
    private val ownUserId: String,
    /** False for a view of older history around one message; see [paginateForwards]. */
    val isLive: Boolean,
    /** The message whose thread this shows, and sends into; null for the whole chat. */
    val threadRoot: String?,
    private val pins: RoomPins,
    private val bridges: BridgeLookup,
    private val onClosed: (ConversationTimeline) -> Unit,
) : AutoCloseable {

    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handles = mutableListOf<TaskHandle>()

    private val _entries = MutableStateFlow<List<TimelineEntry>>(emptyList())
    val entries: StateFlow<List<TimelineEntry>> = _entries.asStateFlow()

    private val _paginating = MutableStateFlow(false)
    val paginating: StateFlow<Boolean> = _paginating.asStateFlow()

    private val _reachedStart = MutableStateFlow(false)
    val reachedStart: StateFlow<Boolean> = _reachedStart.asStateFlow()

    private val _reachedEnd = MutableStateFlow(isLive)

    /** Always true for a live timeline; otherwise whether the latest message is loaded. */
    val reachedEnd: StateFlow<Boolean> = _reachedEnd.asStateFlow()

    private val members = java.util.concurrent.ConcurrentHashMap<String, MemberInfo>()

    private val _typing = MutableStateFlow<List<MemberInfo>>(emptyList())

    /** Other people typing right now. */
    val typing: StateFlow<List<MemberInfo>> = _typing.asStateFlow()

    private val _info = MutableStateFlow(
        ConversationInfo(room.id(), room.displayName() ?: room.id(), room.avatarUrl(), false, 0),
    )
    val info: StateFlow<ConversationInfo> = _info.asStateFlow()

    /** Ids of every message pinned here, for everyone or just for you. */
    val pinnedIds: Flow<Set<String>> =
        combine(_info, pins.records) { info, own -> pinnedIds(info, own) }.distinctUntilChanged()

    private fun pinnedIds(info: ConversationInfo = _info.value, own: PinRecords = pins.records.value): Set<String> =
        info.pinnedEventIds.toSet() + own.pinned

    /** Quoted messages fetched by [loadReplyDetails], by event id. */
    private val replies = java.util.concurrent.ConcurrentHashMap<String, ReplyPreview>()
    private val loadingReplies = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Rust calls listeners on its own threads; funnel diffs through a channel
    // so they're applied in order on one coroutine.
    private val diffs = Channel<List<TimelineDiff>>(Channel.UNLIMITED)

    internal suspend fun start() {
        scope.launch {
            val items = mutableListOf<TimelineEntry>()
            for (batch in diffs) {
                batch.forEach { items.apply(TimelineMapper.diff(it, ownUserId)) }
                pins.observe(PinNotices.read(items, ownUserId))
                val pinned = pinnedIds()
                _entries.value = items.withLoadedReplies(replies).map { it.pinnedIn(pinned) }
            }
        }
        // An empty batch republishes the entries with the pins marked.
        scope.launch { pinnedIds.collect { diffs.trySend(emptyList()) } }
        scope.launch {
            while (true) {
                pins.reload()
                // Picks up pins made on another device (sync updates the store).
                delay(PINS_REFRESH_MS)
            }
        }
        handles += timeline.addListener(object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                diffs.trySend(diff)
            }
        })
        // Only a whole live chat reports this; paginate() keeps track for the others.
        if (isLive && threadRoot == null) handles += timeline.subscribeToBackPaginationStatus(object : PaginationStatusListener {
            override fun onUpdate(status: PaginationStatus) {
                when (status) {
                    is PaginationStatus.Idle -> {
                        _paginating.value = false
                        _reachedStart.value = status.hitTimelineStart
                    }
                    is PaginationStatus.Paginating -> _paginating.value = true
                }
            }
        })
        handles += room.subscribeToTypingNotifications(object : TypingNotificationsListener {
            override fun call(typingUserIds: List<String>) {
                scope.launch {
                    _typing.value = typingUserIds.filter { it != ownUserId }.map { member(it) }
                }
            }
        })
        handles += room.subscribeToRoomInfoUpdates(object : RoomInfoListener {
            override fun call(roomInfo: RoomInfo) {
                _info.value = roomInfo.toConversationInfo()
            }
        })
        try {
            _info.value = room.roomInfo().toConversationInfo()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best effort: the RoomInfo subscription fills it in on the next update.
        }
    }

    /** Loads older history. Safe to call repeatedly; the SDK de-duplicates. */
    fun paginateBackwards(count: Int = 30) {
        if (_reachedStart.value) return
        if (!isLive || threadRoot != null) return paginate(_reachedStart) { timeline.paginateBackwards(count.toUShort()) }
        scope.launch {
            try {
                timeline.paginateBackwards(count.toUShort())
            } catch (_: Exception) {
                // Status listener goes back to idle; the user can scroll to try again.
            }
        }
    }

    /**
     * Loads [count] older events and waits for them, for going through history
     * rather than scrolling. Returns whether the start is reached; throws if
     * they can't be fetched.
     */
    internal suspend fun loadOlder(count: Int): Boolean {
        if (_reachedStart.value) return true
        val atStart = timeline.paginateBackwards(count.toUShort())
        if (atStart) _reachedStart.value = true
        return atStart
    }

    /** Loads newer messages after an older part of the history. Nothing to do for a live timeline. */
    fun paginateForwards(count: Int = 30) {
        if (!_reachedEnd.value) paginate(_reachedEnd) { timeline.paginateForwards(count.toUShort()) }
    }

    /** One request at a time in either direction; [load] returns whether it hit the end, kept in [ended]. */
    private fun paginate(ended: MutableStateFlow<Boolean>, load: suspend () -> Boolean) {
        if (!_paginating.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                ended.value = load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The screen asks again while it's scrolled there; don't spin while offline.
                delay(RETRY_PAUSE_MS)
            } finally {
                _paginating.value = false
            }
        }
    }

    /** Sends [text] as Markdown (rendered to HTML when it has formatting), notifying the people in [mentions]. */
    suspend fun sendText(text: String, mentions: List<MentionSpan> = emptyList()) {
        timeline.send(markdown(text, mentions) ?: return)
    }

    /** Replies to [eventId] with [text] (Markdown). */
    suspend fun reply(text: String, eventId: String, mentions: List<MentionSpan> = emptyList()) {
        timeline.sendReply(markdown(text, mentions) ?: return, eventId)
    }

    /** The message to send for [text], or null if there's nothing in it. */
    private fun markdown(text: String, mentions: List<MentionSpan>): RoomMessageEventContentWithoutRelation? {
        val message = MentionText(text, mentions).trimmed()
        if (message.text.isEmpty()) return null
        val content = messageEventContentFromMarkdown(message.markdown())
        val who = message.toFfi() ?: return content
        return content.use { it.withMentions(who) }
    }

    private fun MentionText.toFfi(): Mentions? = if (mentions.isEmpty()) null else Mentions(userIds, mentionsEveryone)

    @Volatile private var everyoneLookup: Deferred<BridgeLookup.Lookup<Boolean>>? = null

    /** What the bridge says about "@room" here; null if it doesn't say or can't be asked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun bridgePassesEveryone(): Boolean? {
        // One that failed is asked again, the others are kept.
        val lookup = everyoneLookup?.takeUnless { it.isCompleted && it.getCompleted() == BridgeLookup.Lookup.Failed }
            ?: scope.async { bridges.everyoneMention(room.id()) }.also { everyoneLookup = it }
        return (lookup.await() as? BridgeLookup.Lookup.Found)?.value
    }

    @Volatile private var threadLookup: Deferred<BridgeLookup.Lookup<Boolean>>? = null

    /**
     * Whether a thread started here arrives as one. Plain Matrix chats have
     * them; a bridge has to say so, or to have brought some in without saying
     * either way. Otherwise the other side would get an ordinary reply.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun canStartThreads(): Boolean {
        if (_info.value.network == null) return true
        val lookup = threadLookup?.takeUnless { it.isCompleted && it.getCompleted() == BridgeLookup.Lookup.Failed }
            ?: scope.async { bridges.threads(room.id()) }.also { threadLookup = it }
        return (lookup.await() as? BridgeLookup.Lookup.Found)?.value
            ?: entries.value.any { it is TimelineEntry.Message && !it.isOwn && it.inThread }
    }

    /**
     * The people you can mention here, those who wrote most recently first, and
     * everyone at once where that's allowed. Fetches the member list if needed.
     * Comes a second time if the bridge's answer about "Everyone" changes it,
     * so a slow server doesn't hold up the people.
     */
    fun mentionCandidates(): Flow<List<MentionCandidate>> = flow {
        val lastWrote = HashMap<String, Int>()
        entries.value.forEachIndexed { i, entry -> if (entry is TimelineEntry.Message) lastWrote[entry.senderId] = i }
        val people = room.allMembers()
            .filter { it.userId != ownUserId && !it.isInvited && !it.isService && !looksLikeBridgeBot(it.userId) }
            .sortedWith(compareByDescending<RoomMember> { lastWrote[it.userId] ?: -1 }.thenBy { it.name.lowercase() })
            .map { MentionCandidate(it.userId, it.name, it.avatarUrl) }
        val allowed = people.size > 1 &&
            runCatching { room.roomInfo().powerLevels?.use { it.canOwnUserTriggerRoomNotification() } }.getOrNull() == true
        fun list(everyone: Boolean) = if (allowed && everyone) people + MentionCandidate(EVERYONE, "Everyone", null) else people
        val network = _info.value.network
        emit(list(MentionReader.canReachEveryone(network)))
        if (allowed && network != null) emit(list(MentionReader.canReachEveryone(network, bridgePassesEveryone())))
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /**
     * Shares a location. [isSenderLocation] marks it as "where I am" rather
     * than a dropped pin. The text fallback carries an OpenStreetMap link, so
     * bridges and clients without map support still get something useful.
     */
    suspend fun sendLocation(
        point: GeoPoint,
        description: String? = null,
        isSenderLocation: Boolean = true,
        inReplyTo: String? = null,
    ) {
        val label = description?.trim()?.takeIf { it.isNotEmpty() }
        timeline.sendLocation(
            body = point.fallbackText(label),
            geoUri = point.toGeoUri(),
            description = label,
            zoomLevel = 15.toUByte(),
            assetType = if (isSenderLocation) AssetType.SENDER else AssetType.PIN,
            repliedToEventId = inReplyTo,
        )
    }

    /**
     * Starts an MSC3381 poll. [maxSelections] 1 is single choice; anonymous
     * polls hide results until they end.
     */
    suspend fun createPoll(question: String, answers: List<String>, maxSelections: Int, anonymous: Boolean) {
        val q = question.trim()
        val options = answers.map { it.trim() }.filter { it.isNotEmpty() }
        require(q.isNotEmpty() && options.size >= 2) { "A poll needs a question and at least two answers" }
        timeline.createPoll(
            question = q,
            answers = options,
            maxSelections = maxSelections.coerceIn(1, options.size).toUByte(),
            pollKind = if (anonymous) PollKind.UNDISCLOSED else PollKind.DISCLOSED,
        )
    }

    /** Votes in a poll; [answerIds] replaces your previous vote (empty withdraws it). */
    suspend fun vote(pollEventId: String, answerIds: List<String>) {
        timeline.sendPollResponse(pollEventId, answerIds)
    }

    /** Closes a poll you started. Everyone sees the final results. */
    suspend fun endPoll(pollEventId: String, question: String) {
        timeline.endPoll(pollEventId, "The poll \"$question\" has ended.")
    }

    /**
     * Uploads a recorded voice message. [waveform] is loudness 0..1; it's
     * resampled to the ~100 points other clients expect.
     */
    suspend fun sendVoice(
        file: File,
        mimetype: String,
        durationMillis: Long,
        waveform: List<Float>,
        inReplyTo: String? = null,
    ) = withContext(Dispatchers.IO) {
        val params = UploadParameters(
            source = UploadSource.File(file.path),
            caption = null,
            formattedCaption = null,
            mentions = null,
            inReplyTo = inReplyTo,
        )
        timeline.sendVoiceMessage(
            params = params,
            audioInfo = AudioInfo(
                duration = java.time.Duration.ofMillis(durationMillis),
                size = file.length().toULong(),
                mimetype = mimetype,
            ),
            waveform = Waveform.resample(waveform, Waveform.SEND_POINTS),
        ).join()
    }

    /** Replaces the text of your own message [target]. */
    suspend fun edit(target: EventRef, text: String, mentions: List<MentionSpan> = emptyList()) {
        timeline.edit(target.toFfi(), EditedContent.RoomMessage(markdown(text, mentions) ?: return))
    }

    /**
     * Fetches the quoted message [quotedEventId] when it's older than the
     * loaded history, and fills it in on every reply to it. Safe to call
     * repeatedly; calling again after a failure retries.
     *
     * Not the SDK's fetchDetailsForEvent: that wants the id of the reply, and
     * never finishes for replies that aren't plain messages, such as stickers.
     */
    fun loadReplyDetails(quotedEventId: String) {
        if (replies[quotedEventId]?.state == ReplyPreview.State.Ready) return
        if (!loadingReplies.add(quotedEventId)) return
        scope.launch {
            try {
                replies[quotedEventId] = try {
                    timeline.loadReplyDetails(quotedEventId).use { TimelineMapper.replyPreview(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ReplyPreview.unavailable(quotedEventId)
                }
                // An empty batch republishes the entries with the quote filled in.
                diffs.trySend(emptyList())
            } finally {
                loadingReplies.remove(quotedEventId)
            }
        }
    }

    /** Tells the room you're typing (or stopped). Best effort. */
    suspend fun setTyping(typing: Boolean) {
        try {
            room.typingNotice(typing)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Display name and avatar of a member, for receipts and typing. Cached. */
    suspend fun member(userId: String): MemberInfo {
        members[userId]?.let { return it }
        val info = MemberInfo(
            userId,
            runCatching { room.memberDisplayName(userId) }.getOrNull(),
            runCatching { room.memberAvatarUrl(userId) }.getOrNull(),
        )
        members[userId] = info
        return info
    }

    private val rulesLock = Mutex()
    private var rules: ReactionRules? = null

    /** Which reactions reach the others here. Cached; if the server can't be asked, any, until the next time. */
    suspend fun reactionRules(): ReactionRules = rulesLock.withLock {
        rules?.let { return it }
        when (val answer = bridges.reactionRules(room.id())) {
            is BridgeLookup.Lookup.Found -> answer.value.also { rules = it }
            BridgeLookup.Lookup.None -> ReactionRules.ANY.also { rules = it }
            BridgeLookup.Lookup.Failed -> ReactionRules.ANY
        }
    }

    suspend fun toggleReaction(target: EventRef, key: String) {
        timeline.toggleReaction(target.toFfi(), key)
    }

    /**
     * Pins or unpins the message [eventId]: for everyone if the room allows it,
     * else just for you. Bridged chats are always just for you, because no
     * bridge passes a pin on, so the other person wouldn't see it anyway.
     */
    suspend fun setPinned(eventId: String, pinned: Boolean): PinReach {
        val chat = _info.value
        val forEveryone = eventId in chat.pinnedEventIds
        if (pinned) {
            if (forEveryone) return PinReach.Everyone
            if (chat.canPin && chat.network == null) {
                timeline.pinEvent(eventId)
                return PinReach.Everyone
            }
            pins.set(eventId, pinned = true)
            return PinReach.OnlyYou
        }
        if (forEveryone) {
            if (!chat.canPin) throw PinNotAllowed()
            timeline.unpinEvent(eventId)
        }
        if (eventId in pins.records.value.pinned) pins.set(eventId, pinned = false)
        return if (forEveryone) PinReach.Everyone else PinReach.OnlyYou
    }

    /** Fetches one message by itself, wherever it is in the history; null if it's gone. */
    internal suspend fun message(eventId: String): TimelineEntry.Message? =
        timeline.loadReplyDetails(eventId).use { TimelineMapper.single(it, ownUserId) }

    suspend fun redact(target: EventRef) {
        timeline.redactEvent(target.toFfi(), reason = null)
    }

    /**
     * Best effort; a failed receipt is retried next time the user reaches the
     * bottom. [public] false sends a private receipt: your other devices
     * learn you've read it, other people don't.
     */
    suspend fun markAsRead(public: Boolean = true) {
        try {
            timeline.markAsRead(if (public) ReceiptType.READ else ReceiptType.READ_PRIVATE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /**
     * Marks the chat read up to [eventId], or to the end if null, and drops a
     * manual "unread" mark. For when the chat isn't on screen: messages after
     * [eventId] stay unread, and unlike [markAsRead] it throws if it fails.
     */
    suspend fun markAsReadUpTo(eventId: String?, public: Boolean = true) {
        val type = if (public) ReceiptType.READ else ReceiptType.READ_PRIVATE
        if (eventId != null) timeline.sendReadReceipt(type, eventId) else timeline.markAsRead(type)
        if (room.roomInfo().isMarkedUnread) room.setUnreadFlag(false)
    }

    /**
     * Retries a message that failed to send. Re-enables the room's send queue
     * first, since a failure disables it; recoverable failures then go out by
     * themselves and unrecoverable ones are explicitly retried.
     */
    suspend fun retrySend(target: EventRef) {
        room.enableSendQueue(true)
        timeline.retrySend(target.toFfi(), SendTarget.Event)
    }

    /** Drops a message that hasn't been sent yet. */
    suspend fun cancelSend(target: EventRef) {
        timeline.abortSend(target.toFfi(), SendTarget.Event)
    }

    /**
     * Uploads [file] and posts it. Images and videos get their dimensions so
     * other clients can lay them out before downloading. Returns once the SDK
     * has queued the upload; the local echo shows progress in the timeline.
     */
    suspend fun sendAttachment(
        file: File,
        mimetype: String?,
        caption: String? = null,
        width: Int? = null,
        height: Int? = null,
        inReplyTo: String? = null,
        /** The people named in [caption]. */
        mentions: List<MentionSpan> = emptyList(),
    ) = withContext(Dispatchers.IO) {
        val text = caption?.takeIf { it.isNotBlank() }?.let { MentionText(it, mentions) }
        val params = UploadParameters(
            source = UploadSource.File(file.path),
            caption = text?.text,
            formattedCaption = text?.html()?.let { FormattedBody(MessageFormat.Html, it) },
            mentions = text?.toFfi(),
            inReplyTo = inReplyTo,
        )
        val size = file.length().toULong()
        val handle = when {
            mimetype?.startsWith("image/") == true -> timeline.sendImage(
                params = params,
                thumbnailSource = null,
                imageInfo = ImageInfo(
                    height = height?.toULong(),
                    width = width?.toULong(),
                    mimetype = mimetype,
                    size = size,
                    thumbnailInfo = null,
                    thumbnailSource = null,
                    blurhash = null,
                    isAnimated = AnimatedImages.isAnimated(file, mimetype),
                ),
            )
            mimetype?.startsWith("video/") == true -> timeline.sendVideo(
                params = params,
                thumbnailSource = null,
                videoInfo = VideoInfo(
                    duration = null,
                    height = height?.toULong(),
                    width = width?.toULong(),
                    mimetype = mimetype,
                    size = size,
                    thumbnailInfo = null,
                    thumbnailSource = null,
                    blurhash = null,
                ),
            )
            else -> timeline.sendFile(
                params = params,
                fileInfo = FileInfo(
                    mimetype = mimetype,
                    size = size,
                    thumbnailInfo = null,
                    thumbnailSource = null,
                ),
            )
        }
        handle.join()
    }

    /**
     * Sends [files] in order, one message each; [caption] and [inReplyTo] go on
     * the first. Finishes even if the chat is closed meanwhile. Throws
     * [AttachmentsNotSent] if one can't be queued; the ones after it aren't tried.
     */
    suspend fun sendAttachments(
        files: List<OutgoingFile>,
        caption: String?,
        inReplyTo: String?,
        mentions: List<MentionSpan> = emptyList(),
    ) = closer.hold {
        files.forEachIndexed { i, item ->
            val first = i == 0
            try {
                sendAttachment(
                    item.file, item.mimetype, caption.takeIf { first }, item.width, item.height,
                    inReplyTo.takeIf { first }, mentions.takeIf { first }.orEmpty(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AttachmentsNotSent(i, e)
            }
        }
    }

    /**
     * Re-sends [body] (a message from any chat) here as your own message. Text
     * keeps its formatting and emotes stay emotes.
     * Files are fetched with [download] and uploaded again into [tempDir], so
     * this works between encrypted rooms and into bridged chats, which need a
     * normal upload. Voice stays a voice message, a location becomes a dropped
     * pin, and a poll starts fresh. Throws if [body] can't be forwarded.
     */
    suspend fun forward(body: MessageBody, download: suspend (MediaRef) -> ByteArray, tempDir: File) {
        suspend fun fetch(media: MediaRef, filename: String): File {
            val bytes = download(media)
            return withContext(Dispatchers.IO) {
                val dir = File(tempDir, java.util.UUID.randomUUID().toString()).apply { mkdirs() }
                File(dir, Forwarding.safeFilename(filename)).apply { writeBytes(bytes) }
            }
        }
        when (body) {
            is MessageBody.Text -> sendForwardedText(body)
            is MessageBody.Attachment -> {
                val mimetype = body.mimetype ?: if (body.kind == AttachmentKind.Sticker) "image/png" else null
                sendAttachment(fetch(body.media, body.filename), mimetype, body.caption, body.width, body.height)
            }
            is MessageBody.Voice -> sendVoice(
                fetch(body.media, body.filename),
                body.mimetype ?: "audio/ogg",
                body.durationMillis ?: 0L,
                body.waveform,
            )
            is MessageBody.Location -> {
                val point = body.point
                // Always a pin: someone else's "where I am" isn't where you are.
                if (point != null) sendLocation(point, body.description, isSenderLocation = false) else sendText(body.body)
            }
            is MessageBody.Poll -> createPoll(
                body.question,
                body.options.map { it.text },
                body.maxSelections,
                body.isAnonymous,
            )
            else -> throw IllegalArgumentException("This kind of message can't be forwarded")
        }
    }

    /**
     * Sends [text] exactly as it was written: its HTML formatting kept, and an
     * emote ("/me waves") still an emote. Unlike [sendText] the plain body is
     * not read as Markdown, so a forward can't change how it looks. A bot's
     * notice goes out as ordinary text, since you are the one sending it.
     */
    private suspend fun sendForwardedText(original: MessageBody.Text) {
        val text = Forwarding.withoutReplyFallback(original)
        if (text.body.isBlank()) return
        val html = text.html?.takeIf { it.isNotBlank() }
        val emote = text.style == TextStyle.Emote
        val content = when {
            html != null && emote -> org.matrix.rustcomponents.sdk.messageEventContentFromHtmlAsEmote(text.body, html)
            html != null -> org.matrix.rustcomponents.sdk.messageEventContentFromHtml(text.body, html)
            emote -> org.matrix.rustcomponents.sdk.messageEventContentNew(
                org.matrix.rustcomponents.sdk.MessageType.Emote(org.matrix.rustcomponents.sdk.EmoteMessageContent(text.body, null)),
            )
            else -> org.matrix.rustcomponents.sdk.messageEventContentNew(
                org.matrix.rustcomponents.sdk.MessageType.Text(org.matrix.rustcomponents.sdk.TextMessageContent(text.body, null)),
            )
        }
        timeline.send(content)
    }

    private val closer = DeferredClose(::closeNow)

    /** Closes once any [sendAttachments] still queueing is done, so leaving the chat can't cut it short. */
    override fun close() = closer.close()

    private fun closeNow() {
        if (!closed.compareAndSet(false, true)) return
        onClosed(this)
        handles.forEach { it.cancel() }
        handles.clear()
        diffs.close()
        scope.cancel()
        timeline.destroy()
    }

    private fun EventRef.toFfi(): EventOrTransactionId = when (this) {
        is EventRef.Remote -> EventOrTransactionId.EventId(eventId)
        is EventRef.Local -> EventOrTransactionId.TransactionId(transactionId)
    }

    private fun RoomInfo.toConversationInfo() = ConversationInfo(
        roomId = id,
        name = displayName ?: id,
        avatarUrl = avatarUrl,
        isDirect = isDirect,
        memberCount = joinedMembersCount.toLong(),
        pinnedEventIds = pinnedEventIds,
        canPin = powerLevels?.use { it.canOwnUserPinUnpin() } == true,
        network = Network.forRoom(serviceMembers, heroes.map { it.userId }, ownUserId),
    )

    private fun TimelineEntry.pinnedIn(ids: Set<String>): TimelineEntry =
        if (this is TimelineEntry.Message && (id as? EventRef.Remote)?.eventId in ids) copy(isPinned = true) else this

    private companion object {
        const val RETRY_PAUSE_MS = 3_000L
        const val PINS_REFRESH_MS = 30_000L
    }
}
