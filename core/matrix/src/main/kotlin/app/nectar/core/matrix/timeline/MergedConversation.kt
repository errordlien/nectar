package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.mentions.MentionCandidate
import app.nectar.core.matrix.mentions.MentionSpan
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Where new messages in a [MergedConversation] go; [automatic] when it follows the conversation. */
data class SendRoute(val roomId: String, val network: Network, val automatic: Boolean)

/**
 * Every room you share with one (linked) person, shown and used as a single
 * conversation: the same behaviour as Android's merged chat, packaged so a
 * client that has no ViewModel (the Windows app) can use it directly.
 *
 * Reading interleaves the rooms with [MergedTimeline]. Actions on a message
 * (react, edit, delete, vote, reply) go to the room that message is in; new
 * messages go to [sendRoute]: the network you picked, else the one they last
 * wrote on. A plain chat is just a merged conversation with one part.
 *
 * Owns its timelines: [close] closes them all.
 */
class MergedConversation private constructor(val parts: List<Part>) : AutoCloseable {

    /** One room's live timeline and the network it's on (null for plain Matrix or unknown). */
    class Part(val roomId: String, val network: Network?, val timeline: ConversationTimeline)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** True when this shows several networks of one person. */
    val isMerged: Boolean get() = parts.size > 1

    val roomIds: List<String> get() = parts.map { it.roomId }

    private fun snapshot() = parts.map { TimelineSource(it.roomId, it.network, it.timeline.entries.value, it.timeline.reachedStart.value) }

    private val sources: StateFlow<List<TimelineSource>> = combine(
        parts.map { p ->
            combine(p.timeline.entries, p.timeline.reachedStart) { entries, start ->
                TimelineSource(p.roomId, p.network, entries, start)
            }
        },
    ) { it.toList() }.stateIn(scope, SharingStarted.Eagerly, snapshot())

    private fun entriesOf(s: List<TimelineSource>): List<TimelineEntry> = when (s.size) {
        0 -> emptyList()
        1 -> s[0].entries
        else -> MergedTimeline.merge(s)
    }

    /** Oldest first, like [ConversationTimeline.entries]. */
    val entries: StateFlow<List<TimelineEntry>> =
        sources.map(::entriesOf).stateIn(scope, SharingStarted.Eagerly, entriesOf(sources.value))

    /** True unless this shows older history around one message. */
    val isLive: Boolean get() = parts.all { it.timeline.isLive }

    /** The message whose thread this shows; null for a whole chat. */
    val threadRoot: String? get() = parts.first().timeline.threadRoot

    /** Whether a thread started at [message] arrives as one; see [ConversationTimeline.canStartThreads]. */
    suspend fun canStartThreads(message: EventRef): Boolean = partOf(message).canStartThreads()

    /** Whether the latest messages are loaded; always true when [isLive]. */
    val reachedEnd: StateFlow<Boolean> = combine(parts.map { it.timeline.reachedEnd }) { ends -> ends.all { it } }
        .stateIn(scope, SharingStarted.Eagerly, isLive)

    val reachedStart: StateFlow<Boolean> =
        sources.map { s -> s.isNotEmpty() && s.all { it.reachedStart } }
            .stateIn(scope, SharingStarted.Eagerly, sources.value.all { it.reachedStart })

    /** Other people typing, on any of the networks. */
    val typing: StateFlow<List<MemberInfo>> = (
        if (parts.isEmpty()) flowOf(emptyList()) else combine(parts.map { it.timeline.typing }) { a -> a.flatMap { it }.distinctBy { it.userId } }
        ).stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The networks you can send on; empty for a plain chat. */
    val sendOptions: List<SendRoute> =
        if (isMerged) parts.map { SendRoute(it.roomId, it.network ?: Network.Matrix, automatic = false) } else emptyList()

    private val chosenRoom = MutableStateFlow<String?>(null)

    /** Where a new (non-reply) message goes. Null for a plain chat. */
    val sendRoute: StateFlow<SendRoute?> = combine(chosenRoom, entries) { chosen, list -> route(chosen, list) }
        .stateIn(scope, SharingStarted.Eagerly, route(null, entries.value))

    private fun route(chosen: String?, list: List<TimelineEntry>): SendRoute? {
        if (!isMerged) return null
        val picked = chosen?.takeIf { c -> parts.any { it.roomId == c } }
        val room = picked ?: MergedTimeline.defaultSendRoom(list) ?: parts.first().roomId
        return SendRoute(room, parts.firstOrNull { it.roomId == room }?.network ?: Network.Matrix, automatic = picked == null)
    }

    /** Picks the network to send on; null goes back to following the conversation. */
    fun chooseSendRoom(roomId: String?) {
        chosenRoom.value = roomId
    }

    /** The timeline new messages go to. */
    private fun sendPart(): ConversationTimeline {
        if (!isMerged) return parts.first().timeline
        val room = sendRoute.value?.roomId
        return (parts.firstOrNull { it.roomId == room } ?: parts.first()).timeline
    }

    /** The room holding the message [ref]. */
    fun roomOf(ref: EventRef): String? {
        if (!isMerged) return parts.first().roomId
        return entries.value.firstNotNullOfOrNull { e -> (e as? TimelineEntry.Message)?.takeIf { it.id == ref }?.roomId }
            ?: olderMessages[ref]
    }

    /** Rooms of messages from further back than [entries], noted by [noteRoom]. */
    private val olderMessages = ConcurrentHashMap<EventRef, String>()

    /** Says that [ref], picked from a view of older history, is in [roomId], so a reply or edit goes there. */
    fun noteRoom(ref: EventRef, roomId: String) {
        olderMessages[ref] = roomId
    }

    private fun partOf(ref: EventRef): ConversationTimeline {
        val room = roomOf(ref)
        return (parts.firstOrNull { it.roomId == room } ?: parts.first()).timeline
    }

    /** Replies can't cross rooms, so a reply goes where the quoted message is. */
    private fun partFor(replyTo: String?): ConversationTimeline =
        if (replyTo != null) partOf(EventRef.Remote(replyTo)) else sendPart()

    /** The room a send (optionally replying to [replyTo]) lands in, e.g. for send-later. */
    fun roomFor(replyTo: String? = null): String =
        if (replyTo != null) roomOf(EventRef.Remote(replyTo)) ?: parts.first().roomId
        else sendRoute.value?.roomId ?: parts.first().roomId

    /** Loads older history, only from the rooms holding the merged view back. */
    fun paginateBackwards() {
        if (!isMerged) return parts.first().timeline.paginateBackwards()
        val rooms = MergedTimeline.roomsToPaginate(sources.value)
        parts.filter { it.roomId in rooms }.forEach { it.timeline.paginateBackwards() }
    }

    /**
     * Like [paginateBackwards], [count] events per room, but waits for them.
     * Returns whether every room is at its start; throws if one can't load.
     */
    internal suspend fun loadOlder(count: Int): Boolean = coroutineScope {
        val rooms = if (isMerged) MergedTimeline.roomsToPaginate(snapshot()).toSet() else roomIds.toSet()
        parts.filter { it.roomId in rooms }.map { async { it.timeline.loadOlder(count) } }.awaitAll()
        parts.all { it.timeline.reachedStart.value }
    }

    /** Loads newer messages when this shows older history. */
    fun paginateForwards() = parts.forEach { it.timeline.paginateForwards() }

    suspend fun markAsRead(public: Boolean = true) = parts.forEach { it.timeline.markAsRead(public) }

    suspend fun setTyping(typing: Boolean) = sendPart().setTyping(typing)

    /** Fetches the message [message] quotes, from the room they're both in. */
    fun loadReplyDetails(message: TimelineEntry.Message) {
        val quoted = message.inReplyTo?.eventId ?: return
        (parts.firstOrNull { it.roomId == message.roomId } ?: parts.first()).timeline.loadReplyDetails(quoted)
    }

    /**
     * The people you can mention here. None in a merged chat: that's one
     * person, with a different account on each network.
     */
    fun mentionCandidates(): Flow<List<MentionCandidate>> =
        if (isMerged) flowOf(emptyList()) else parts.first().timeline.mentionCandidates()

    suspend fun sendText(text: String, mentions: List<MentionSpan> = emptyList()) = sendPart().sendText(text, mentions)

    suspend fun reply(text: String, eventId: String, mentions: List<MentionSpan> = emptyList()) =
        partOf(EventRef.Remote(eventId)).reply(text, eventId, mentions)

    suspend fun edit(target: EventRef, text: String, mentions: List<MentionSpan> = emptyList()) =
        partOf(target).edit(target, text, mentions)

    suspend fun sendAttachment(
        file: File,
        mimetype: String?,
        caption: String? = null,
        width: Int? = null,
        height: Int? = null,
        inReplyTo: String? = null,
    ) = partFor(inReplyTo).sendAttachment(file, mimetype, caption, width, height, inReplyTo)

    /** See [ConversationTimeline.sendAttachments]. The room is chosen once, so all of them land together. */
    suspend fun sendAttachments(
        files: List<OutgoingFile>,
        caption: String?,
        inReplyTo: String?,
        mentions: List<MentionSpan> = emptyList(),
    ) = partFor(inReplyTo).sendAttachments(files, caption, inReplyTo, mentions)

    suspend fun sendVoice(file: File, mimetype: String, durationMillis: Long, waveform: List<Float>, inReplyTo: String? = null) =
        partFor(inReplyTo).sendVoice(file, mimetype, durationMillis, waveform, inReplyTo)

    suspend fun sendLocation(point: GeoPoint, description: String? = null, isSenderLocation: Boolean = true, inReplyTo: String? = null) =
        partFor(inReplyTo).sendLocation(point, description, isSenderLocation, inReplyTo)

    suspend fun createPoll(question: String, answers: List<String>, maxSelections: Int, anonymous: Boolean) =
        sendPart().createPoll(question, answers, maxSelections, anonymous)

    suspend fun vote(pollEventId: String, answerIds: List<String>) = partOf(EventRef.Remote(pollEventId)).vote(pollEventId, answerIds)

    suspend fun endPoll(pollEventId: String, question: String) = partOf(EventRef.Remote(pollEventId)).endPoll(pollEventId, question)

    /** See [ConversationTimeline.reactionRules]: those of the room [target] is in. */
    suspend fun reactionRules(target: EventRef): ReactionRules = partOf(target).reactionRules()

    /** Name and avatar of someone who wrote or reacted to [message]. */
    suspend fun member(message: TimelineEntry.Message, userId: String): MemberInfo =
        (parts.firstOrNull { it.roomId == message.roomId } ?: parts.first()).timeline.member(userId)

    suspend fun toggleReaction(target: EventRef, key: String) = partOf(target).toggleReaction(target, key)

    /** See [ConversationTimeline.setPinned]. */
    suspend fun setPinned(eventId: String, pinned: Boolean): PinReach = partOf(EventRef.Remote(eventId)).setPinned(eventId, pinned)

    suspend fun redact(target: EventRef) = partOf(target).redact(target)

    suspend fun retrySend(target: EventRef) = partOf(target).retrySend(target)

    suspend fun cancelSend(target: EventRef) = partOf(target).cancelSend(target)

    override fun close() {
        scope.cancel()
        parts.forEach { it.timeline.close() }
    }

    companion object {
        /**
         * Opens [rooms] (the first is the one you clicked, and must open; a
         * linked room that fails is left out) and fills the first screen of each.
         */
        suspend fun open(
            rooms: List<Pair<String, Network?>>,
            openTimeline: suspend (String) -> ConversationTimeline,
        ): MergedConversation {
            require(rooms.isNotEmpty()) { "Nothing to open" }
            val parts = ArrayList<Part>(rooms.size)
            try {
                rooms.forEachIndexed { i, (id, network) ->
                    try {
                        parts += Part(id, network, openTimeline(id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (i == 0) throw e
                    }
                }
            } catch (e: Throwable) {
                parts.forEach { it.timeline.close() }
                throw e
            }
            return MergedConversation(parts)
        }
    }
}
