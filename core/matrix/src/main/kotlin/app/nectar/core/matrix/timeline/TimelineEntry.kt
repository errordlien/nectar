package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.media.MediaRef

/**
 * Nectar's own view of a timeline row. The UI only ever sees these, never the
 * FFI types, so SDK churn stays inside :core:matrix and later features
 * (scheduled "send later" bubbles, merged multi-network timelines) can add
 * their own entry kinds alongside.
 */
sealed interface TimelineEntry {
    /** Stable across updates; use as the LazyColumn key. */
    val key: String

    data class DayDivider(override val key: String, val timestampMillis: Long) : TimelineEntry
    data class ReadMarker(override val key: String) : TimelineEntry
    data class TimelineStart(override val key: String) : TimelineEntry

    /** Membership, profile and other state changes, shown as a one-line notice. */
    data class Notice(
        override val key: String,
        val timestampMillis: Long,
        val text: String,
    ) : TimelineEntry

    data class Message(
        override val key: String,
        val id: EventRef,
        val senderId: String,
        val senderName: String?,
        val senderAvatarUrl: String?,
        val isOwn: Boolean,
        val timestampMillis: Long,
        val body: MessageBody,
        val isEdited: Boolean,
        val reactions: List<ReactionGroup>,
        val sendState: SendState,
        /** The message this one replies to. */
        val inReplyTo: ReplyPreview? = null,
        /** You can edit it (your own text message, not yet redacted). */
        val isEditable: Boolean = false,
        /** Who has read up to this message (excluding you), most recent first. */
        val readBy: List<String> = emptyList(),
        /** Part of a thread (shown inline for now). */
        val inThread: Boolean = false,
    ) : TimelineEntry
}

/** The quoted message above a reply. */
data class ReplyPreview(
    val eventId: String,
    val senderId: String?,
    val senderName: String?,
    /** One-line summary; null while loading or if it couldn't be fetched. */
    val text: String?,
    val state: State,
) {
    enum class State { Loading, Ready, Unavailable }
}

/**
 * Identifies an event for actions (react, retry, redact). Local echoes only
 * have a transaction id until the server acknowledges them.
 */
sealed interface EventRef {
    data class Remote(val eventId: String) : EventRef
    data class Local(val transactionId: String) : EventRef
}

sealed interface MessageBody {
    /** [html] is the sanitised-by-us `formatted_body` when the sender sent HTML. */
    data class Text(val body: String, val style: TextStyle = TextStyle.Normal, val html: String? = null) : MessageBody
    data class Attachment(
        val kind: AttachmentKind,
        val filename: String,
        val caption: String?,
        val media: MediaRef,
        /** Thumbnail if the sender provided one; for images, [media] itself works too. */
        val thumbnail: MediaRef?,
        val mimetype: String?,
        val sizeBytes: Long?,
        val width: Int?,
        val height: Int?,
    ) : MessageBody
    data object Redacted : MessageBody
    data object UnableToDecrypt : MessageBody
    data class Unsupported(val description: String) : MessageBody
}

enum class TextStyle { Normal, Notice, Emote }
enum class AttachmentKind { Image, Sticker, Video, Audio, File }

data class ReactionGroup(val key: String, val count: Int, val reactedByMe: Boolean)

enum class SendState { Sending, Sent, Failed }
