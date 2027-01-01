package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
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

    /** Changes when something joins the row, unlike [key]. */
    val latestKey: String get() = key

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
        /** The message that started the thread this one is in; null outside threads, and for that first message itself. */
        val threadRoot: String? = null,
        /** Replies in the thread this message started. */
        val threadReplies: Int = 0,
        /**
         * Somebody else's message whose `m.mentions` names you or everyone. A
         * reply to you counts only if the sender's app or bridge listed you
         * there: Matrix leaves that to them since v1.16 (MSC4142).
         */
        val mentionsMe: Boolean = false,
        /** Pinned in this chat, for everyone or just for you. */
        val isPinned: Boolean = false,
        /**
         * Set only in a merged (one person, several networks) conversation:
         * the room this message lives in, so actions and replies go there.
         */
        val roomId: String? = null,
        /** The network of [roomId], for the badge on each bubble. Null outside merged conversations. */
        val network: Network? = null,
        /**
         * Photos sent together that this row shows as a grid, this one first.
         * Only set by [PhotoAlbums]; empty for every other message.
         */
        val album: List<Message> = emptyList(),
    ) : TimelineEntry {
        val inThread: Boolean get() = threadRoot != null

        override val latestKey: String get() = album.lastOrNull()?.key ?: key

        fun shows(event: EventRef): Boolean = id == event || album.any { it.id == event }

        /** The thread to open from this message: the one it's in, or the one it starts. Null until it's sent. */
        val threadToOpen: String? get() = threadRoot ?: (id as? EventRef.Remote)?.eventId
    }

    /** Thread replies that came one after another, as one row. Only made by [Threads]. */
    data class ThreadActivity(val rootEventId: String, val replies: List<Message>) : TimelineEntry {
        val latest: Message get() = replies.last()

        // The first one's, so the row stays put as more arrive.
        override val key: String get() = "thread|${replies.first().key}"
        override val latestKey: String get() = latest.key
    }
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

    companion object {
        fun unavailable(eventId: String) = ReplyPreview(eventId, null, null, null, State.Unavailable)
    }
}

/** Fills in quoted messages the timeline doesn't have itself from [loaded], by the quoted event's id. */
internal fun List<TimelineEntry>.withLoadedReplies(loaded: Map<String, ReplyPreview>): List<TimelineEntry> =
    if (loaded.isEmpty()) toList() else map { entry ->
        val reply = (entry as? TimelineEntry.Message)?.inReplyTo
        val found = reply?.takeIf { it.state != ReplyPreview.State.Ready }?.let { loaded[it.eventId] }
        if (found == null) entry else entry.copy(inReplyTo = found)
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
        /** A GIF that came as a video, as bridges send them: plays by itself, on a loop, without sound. */
        val isGif: Boolean = false,
    ) : MessageBody {
        /** Something a video player plays, also when it was sent as a plain file. */
        val isVideo: Boolean
            get() = kind == AttachmentKind.Video || (kind == AttachmentKind.File && mimetype?.startsWith("video/") == true)
    }

    /** A voice message (`m.audio` flagged as voice, MSC3245). */
    data class Voice(
        val media: MediaRef,
        val filename: String,
        val mimetype: String?,
        val sizeBytes: Long?,
        val durationMillis: Long?,
        /** Loudness samples, 0..1, oldest first. Empty if the sender sent none. */
        val waveform: List<Float>,
    ) : MessageBody

    /** A shared location (`m.location`). [description] is the sender's label, if any. */
    data class Location(
        val body: String,
        val geoUri: String,
        val point: GeoPoint?,
        val description: String?,
        /** True when it's the sender's own position rather than a dropped pin. */
        val isSenderLocation: Boolean,
    ) : MessageBody
    /** An MSC3381 poll (`m.poll.start`) with its votes so far, aggregated by the SDK. */
    data class Poll(
        val question: String,
        /** Anonymous polls (undisclosed) only show results once ended. */
        val isAnonymous: Boolean,
        val maxSelections: Int,
        val options: List<PollOption>,
        /** People who voted at all. */
        val voterCount: Int,
        val isEnded: Boolean,
    ) : MessageBody {
        val myVotes: Set<String> get() = options.filter { it.votedByMe }.mapTo(LinkedHashSet()) { it.id }
        val hasVoted: Boolean get() = options.any { it.votedByMe }
        /** Show counts: always once ended; for open polls only if not anonymous and you voted. */
        val showResults: Boolean get() = isEnded || (!isAnonymous && hasVoted)
        val topVotes: Int get() = options.maxOfOrNull { it.votes } ?: 0

        /**
         * Your selection after tapping [optionId], or null if nothing changes.
         * Single choice switches to it; multiple choice toggles it, up to
         * [maxSelections].
         */
        fun selectionAfterTap(optionId: String): List<String>? {
            if (isEnded || options.none { it.id == optionId }) return null
            val mine = myVotes
            return when {
                maxSelections <= 1 -> if (mine == setOf(optionId)) null else listOf(optionId)
                optionId in mine -> (mine - optionId).toList()
                mine.size >= maxSelections -> null
                else -> (mine + optionId).toList()
            }
        }
    }
    data object Redacted : MessageBody
    /** Couldn't decrypt (yet). [reason] says why, and whether verifying this device would help. */
    data class UnableToDecrypt(val reason: UtdReason) : MessageBody
    data class Unsupported(val description: String) : MessageBody
}

data class PollOption(val id: String, val text: String, val votes: Int, val votedByMe: Boolean)

enum class TextStyle { Normal, Notice, Emote }
enum class AttachmentKind { Image, Sticker, Video, Audio, File }

enum class SendState { Sending, Sent, Failed }

/**
 * Why a message can't be decrypted, from the SDK's UTD cause. Wording follows
 * the same causes Element X explains, in plain language.
 */
enum class UtdReason(
    val explanation: String,
    /** Verifying this device (or entering the recovery key) may unlock it. */
    val fixedByVerifying: Boolean,
) {
    /** Keys haven't arrived; they may still come from the sender or from key storage. */
    WaitingForKey(
        "Waiting for the key to this message. Verify this device or enter your recovery key if it doesn't arrive.",
        fixedByVerifying = true,
    ),
    SentBeforeJoined("Sent before you joined, so this device was never given the key.", fixedByVerifying = false),
    HistoryNeedsVerification(
        "Older message. Verify this device to read your history.",
        fixedByVerifying = true,
    ),
    HistoryNeedsKeyStorage(
        "Older message. Turn on key storage on a device that can read it to get history on new devices.",
        fixedByVerifying = false,
    ),
    WithheldUnverifiedDevice(
        "The sender only shares keys with verified devices. Verify this device to read new messages.",
        fixedByVerifying = true,
    ),
    WithheldBySender("The sender chose not to share the key for this message with you.", fixedByVerifying = false),
    IdentityChanged(
        "Hidden because the sender's verified identity changed. Re-verify them to see their messages.",
        fixedByVerifying = false,
    ),
    InsecureDevice(
        "Sent from a device that its owner hasn't verified, or that no longer exists.",
        fixedByVerifying = false,
    ),
    Malformed("This encrypted message is malformed and can't be read.", fixedByVerifying = false),
    Unknown("This message can't be decrypted on this device.", fixedByVerifying = true),
}
