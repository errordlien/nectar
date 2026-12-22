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

    /**
     * [text] without the quote of the message it replied to. Replies from
     * some clients carry that quote inline (an `<mx-reply>` block in the HTML,
     * "> " lines at the start of the body); a forward isn't a reply, so it goes.
     */
    fun withoutReplyFallback(text: MessageBody.Text): MessageBody.Text {
        val html = text.html ?: return text
        if (!MX_REPLY.containsMatchIn(html)) return text
        val lines = text.body.lines()
        val body = if (lines.firstOrNull()?.startsWith("> ") == true) {
            lines.dropWhile { it.startsWith(">") }.dropWhile { it.isBlank() }.joinToString("\n")
        } else {
            text.body
        }
        return text.copy(body = body, html = html.replace(MX_REPLY, "").trim().ifBlank { null })
    }

    private val MX_REPLY = Regex("<mx-reply>.*?</mx-reply>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    private const val MAX_NAME = 120
}
