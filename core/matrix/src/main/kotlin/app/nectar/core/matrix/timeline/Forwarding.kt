package app.nectar.core.matrix.timeline

/** Forwarding a message to another chat (see [ConversationTimeline.forward]). */
object Forwarding {

    /** Whether [message] can be forwarded: sent, not deleted, and a kind we can re-send. */
    fun canForward(message: TimelineEntry.Message): Boolean =
        message.sendState == SendState.Sent && canForward(message.body)

    fun canForward(body: MessageBody): Boolean = when (body) {
        is MessageBody.Text -> body.body.isNotBlank()
        is MessageBody.Attachment, is MessageBody.Voice, is MessageBody.Location -> true
        is MessageBody.Poll -> body.options.size >= 2
        else -> false
    }

    /** A filename safe on Android and Windows, keeping the extension. */
    fun safeFilename(name: String): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.').ifBlank { "file" }
        if (clean.length <= MAX_NAME) return clean
        val ext = clean.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 10 }
        return if (ext == null) clean.take(MAX_NAME) else clean.take(MAX_NAME - ext.length - 1) + "." + ext
    }

    private const val MAX_NAME = 120
}
