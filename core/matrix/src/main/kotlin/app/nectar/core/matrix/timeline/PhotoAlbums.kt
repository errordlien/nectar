package app.nectar.core.matrix.timeline

/**
 * Folds photos and videos sent together into one row, so the chat can show
 * them as a grid. Every network sends them as separate messages, and they stay
 * separate: this only changes how they're drawn, for sent and received alike.
 */
object PhotoAlbums {

    /** Photos further apart than this weren't sent together. Leaves time for each to upload. */
    private const val MAX_GAP_MS = 60_000L

    /** [entries] (oldest first) with each run of photos replaced by one message whose [TimelineEntry.Message.album] holds them. */
    fun group(entries: List<TimelineEntry>): List<TimelineEntry> {
        val out = ArrayList<TimelineEntry>(entries.size)
        val run = ArrayList<TimelineEntry.Message>()
        fun flush() {
            if (run.size > 1) out += lead(run.toList()) else out += run
            run.clear()
        }
        for (entry in entries) {
            val photo = (entry as? TimelineEntry.Message)?.takeIf(::fitsAlbum)
            if (photo == null) {
                flush()
                out += entry
                continue
            }
            if (run.isNotEmpty() && !continues(run.last(), photo)) flush()
            run += photo
        }
        flush()
        return out
    }

    private fun fitsAlbum(message: TimelineEntry.Message): Boolean {
        val body = message.body as? MessageBody.Attachment ?: return false
        return when (body.kind) {
            // GIFs play on their own, and so do keyboard stickers, which are WebP images.
            AttachmentKind.Image -> body.mimetype != "image/gif" && body.mimetype != "image/webp"
            AttachmentKind.Video -> !body.isGif
            else -> false
        } && message.sendState != SendState.Failed && // Shown alone, so it can be retried.
            message.threadReplies == 0 // Shown alone, so its thread can be opened.
    }

    private fun continues(previous: TimelineEntry.Message, next: TimelineEntry.Message): Boolean =
        next.senderId == previous.senderId &&
            next.roomId == previous.roomId &&
            next.threadRoot == previous.threadRoot &&
            next.timestampMillis - previous.timestampMillis in -MAX_GAP_MS..MAX_GAP_MS &&
            // Only the first of a batch carries the text and the reply.
            next.inReplyTo == null && (next.body as MessageBody.Attachment).caption.isNullOrBlank()

    /** The first photo, standing for all: it keeps its key, so the row stays put as more arrive. */
    private fun lead(album: List<TimelineEntry.Message>): TimelineEntry.Message = album.first().copy(
        timestampMillis = album.last().timestampMillis,
        sendState = if (album.any { it.sendState == SendState.Sending }) SendState.Sending else SendState.Sent,
        readBy = album.asReversed().flatMap { it.readBy }.distinct(),
        isPinned = album.any { it.isPinned },
        mentionsMe = album.any { it.mentionsMe },
        // Drawn on each photo instead.
        reactions = emptyList(),
        album = album,
    )
}
