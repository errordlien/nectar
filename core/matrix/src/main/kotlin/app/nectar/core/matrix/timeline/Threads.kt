package app.nectar.core.matrix.timeline

/**
 * Keeps threads from flooding the chat they're in: thread replies that came one
 * after another become one row, which opens the thread. This only changes what's
 * drawn. They still count as unread messages of the chat, so none goes unseen.
 */
object Threads {

    /** [entries] (oldest first) with each run of replies in the same thread as one [TimelineEntry.ThreadActivity]. */
    fun fold(entries: List<TimelineEntry>): List<TimelineEntry> {
        if (entries.none(::folds)) return entries
        val out = ArrayList<TimelineEntry>(entries.size)
        for (entry in entries) {
            if (!folds(entry)) {
                out += entry
                continue
            }
            val reply = entry as TimelineEntry.Message
            val root = reply.threadRoot!!
            val row = out.lastOrNull() as? TimelineEntry.ThreadActivity
            if (row != null && row.rootEventId == root && row.latest.roomId == reply.roomId) {
                out[out.lastIndex] = row.copy(replies = row.replies + reply)
            } else {
                out += TimelineEntry.ThreadActivity(root, listOf(reply))
            }
        }
        return out
    }

    // One that didn't send stays, so it can be retried.
    private fun folds(entry: TimelineEntry) =
        entry is TimelineEntry.Message && entry.threadRoot != null && entry.sendState != SendState.Failed
}

/** One line for a message, in the style of a reply's quote. */
fun MessageBody.summary(): String = when (this) {
    is MessageBody.Text -> body
    is MessageBody.Attachment -> when (kind) {
        AttachmentKind.Image -> "📷 ${caption ?: "Photo"}"
        AttachmentKind.Video -> "🎬 ${caption ?: "Video"}"
        AttachmentKind.Audio -> "🎵 ${caption ?: "Audio"}"
        AttachmentKind.File -> "📎 $filename"
        AttachmentKind.Sticker -> "Sticker"
    }
    is MessageBody.Voice -> "🎤 Voice message"
    is MessageBody.Location -> "📍 ${description?.takeIf { it.isNotBlank() } ?: "Location"}"
    is MessageBody.Poll -> "📊 $question"
    MessageBody.Redacted -> "Message deleted"
    is MessageBody.UnableToDecrypt -> "🔒 Can't be decrypted yet"
    is MessageBody.Unsupported -> description
}
