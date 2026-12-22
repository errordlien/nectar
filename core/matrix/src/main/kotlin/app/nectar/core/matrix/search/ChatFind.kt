package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.util.Links

/** What a [ChatSearch] is narrowed to. */
enum class ChatSection(val label: String) {
    /** Everything shared in the chat; once you type, every message in it. */
    All("All"),
    Images("Images"),
    Videos("Videos"),
    Links("URLs"),
    Polls("Polls"),
    Pinned("Pinned"),
}

/** One result of a [ChatSearch]: a message, or one link in it. */
data class ChatFind(
    /** Different for every result in a list. */
    val key: String,
    val target: MessageTarget,
    val senderId: String,
    val senderName: String?,
    val senderAvatarUrl: String?,
    val isOwn: Boolean,
    /** Null unless the chat shows several networks. */
    val network: Network?,
    val text: String,
    /** The message itself; null if only the search index or the server found it. */
    val message: TimelineEntry.Message?,
    /** The link this result is for, in [ChatSection.Links]. */
    val link: String? = null,
) {
    val attachment: MessageBody.Attachment? get() = message?.body as? MessageBody.Attachment
}

/** Picks and orders what a [ChatSearch] shows. */
object ChatFinds {

    /**
     * The messages in [entries] that belong in [section] and match [query],
     * newest first. [roomId] is the chat's room, for messages that don't say theirs.
     */
    fun inMessages(entries: List<TimelineEntry>, section: ChatSection, query: String, roomId: String): List<ChatFind> {
        // As in the chat list: one letter isn't a search yet.
        val search = query.takeIf(SearchQuery::isSearchable)
        return entries.filterIsInstance<TimelineEntry.Message>().asReversed().flatMap { message ->
            val eventId = (message.id as? EventRef.Remote)?.eventId ?: return@flatMap emptyList()
            val text = textOf(message.body) ?: return@flatMap emptyList()
            if (!belongs(message.body, section, search != null)) return@flatMap emptyList()
            if (search != null && !matches(message, text, section, search)) return@flatMap emptyList()
            val find = ChatFind(
                key = eventId,
                target = MessageTarget(message.roomId ?: roomId, eventId, message.timestampMillis),
                senderId = message.senderId,
                senderName = message.senderName,
                senderAvatarUrl = message.senderAvatarUrl,
                isOwn = message.isOwn,
                network = message.network,
                text = text,
                message = message,
            )
            if (section != ChatSection.Links) return@flatMap listOf(find)
            linksIn(message.body).map { find.copy(key = "$eventId|$it", link = it) }
        }
    }

    /** [loaded] and what the index and server found, newest first, without showing a message twice. */
    fun merge(loaded: List<ChatFind>, hits: List<MessageHit>, networks: Map<String, Network?>): List<ChatFind> {
        val known = loaded.mapTo(HashSet()) { it.target.eventId }
        // The index knows an edited message by its edit, so those are recognised by what they say.
        val edited = loaded.filter { it.message?.isEdited == true }.mapTo(HashSet()) { it.senderId to it.text }
        val people = loaded.associateBy { it.senderId }
        val found = hits.filter { it.eventId !in known && (it.senderId to it.text) !in edited }.map { hit ->
            ChatFind(
                key = hit.eventId,
                target = hit.target,
                senderId = hit.senderId,
                senderName = hit.senderName ?: people[hit.senderId]?.senderName,
                senderAvatarUrl = people[hit.senderId]?.senderAvatarUrl,
                isOwn = hit.isOwn,
                network = networks[hit.room.roomId].takeIf { networks.size > 1 },
                text = hit.text,
                message = null,
            )
        }
        return (loaded + found).distinctBy { it.key }.sortedByDescending { it.target.timestampMillis }
    }

    /** One line saying what a message is; null for ones there's nothing to show of. */
    fun textOf(body: MessageBody): String? = when (body) {
        is MessageBody.Text -> body.body.ifBlank { null }
        is MessageBody.Attachment -> {
            val icon = when (body.kind) {
                AttachmentKind.Image -> "📷"
                AttachmentKind.Video -> "🎬"
                AttachmentKind.Audio -> "🎵"
                AttachmentKind.File -> "📎"
                AttachmentKind.Sticker -> null
            }
            val name = if (body.caption.isNullOrBlank()) body.filename else "${body.caption} (${body.filename})"
            if (icon == null) name else "$icon $name"
        }
        is MessageBody.Voice -> "🎤 Voice message"
        is MessageBody.Location -> "📍 ${body.description ?: "Location"}"
        is MessageBody.Poll -> "📊 ${body.question}"
        MessageBody.Redacted, is MessageBody.UnableToDecrypt, is MessageBody.Unsupported -> null
    }

    private fun linksIn(body: MessageBody): List<String> = when (body) {
        is MessageBody.Text -> Links.shared(body.body, body.html)
        is MessageBody.Attachment -> body.caption?.let { Links.shared(it) }.orEmpty()
        else -> emptyList()
    }

    private fun belongs(body: MessageBody, section: ChatSection, searching: Boolean): Boolean = when (section) {
        ChatSection.All -> searching || body is MessageBody.Voice || body is MessageBody.Poll ||
            body is MessageBody.Attachment && body.kind != AttachmentKind.Sticker || linksIn(body).isNotEmpty()
        ChatSection.Images -> body is MessageBody.Attachment && body.kind == AttachmentKind.Image
        ChatSection.Videos -> body is MessageBody.Attachment && body.kind == AttachmentKind.Video
        ChatSection.Links -> linksIn(body).isNotEmpty()
        ChatSection.Polls -> body is MessageBody.Poll
        ChatSection.Pinned -> true
    }

    private fun matches(message: TimelineEntry.Message, text: String, section: ChatSection, query: String): Boolean {
        val searched = buildList {
            add(text)
            (message.body as? MessageBody.Poll)?.options?.forEach { add(it.text) }
            addAll(linksIn(message.body))
            // Pictures rarely say anything themselves, so who sent them counts. In All that would
            // bring up every message somebody wrote.
            if (section != ChatSection.All) message.senderName?.let(::add)
        }
        return SearchQuery.matches(searched.joinToString("\n"), query)
    }
}
