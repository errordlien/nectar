package app.nectar.core.matrix.mentions

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.timeline.Forwarding
import app.nectar.core.matrix.timeline.MessageBody
import java.net.URLDecoder

/** Stands for everyone in the room where a user id would go. */
const val EVERYONE = "@room"

/** Characters [start] until [end] of a text name [userId] (or [EVERYONE]). */
data class MentionSpan(val start: Int, val end: Int, val userId: String)

/** Somebody who can be mentioned in a chat. [userId] is [EVERYONE] for the whole room. */
data class MentionCandidate(val userId: String, val name: String, val avatarUrl: String?) {
    val isEveryone: Boolean get() = userId == EVERYONE

    /** What a mention of them looks like in the text. */
    val label: String get() = if (isEveryone) EVERYONE else "@" + name.trim().removePrefix("@").replace(WHITESPACE, " ")

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}

/** A message's text with the people mentioned in it, in order and not overlapping. */
data class MentionText(val text: String, val mentions: List<MentionSpan> = emptyList()) {

    /** The people to notify. Someone mentioned twice is only listed once. */
    val userIds: List<String> get() = mentions.map { it.userId }.filter { it != EVERYONE }.distinct()

    val mentionsEveryone: Boolean get() = mentions.any { it.userId == EVERYONE }

    /** Without white space around it, as messages are sent. */
    fun trimmed(): MentionText {
        val from = text.indexOfFirst { !it.isWhitespace() }
        if (from < 0) return MentionText("")
        val out = text.trim()
        return MentionText(
            out,
            mentions.map { it.copy(start = it.start - from, end = it.end - from) }.filter { it.start >= 0 && it.end <= out.length },
        )
    }

    /** This, then [next] on a new line. */
    fun withLine(next: MentionText): MentionText {
        val shift = text.length + 1
        return MentionText(text + "\n" + next.text, mentions + next.mentions.map { it.copy(start = it.start + shift, end = it.end + shift) })
    }

    /** The text as Markdown, each person a link to them: how Matrix clients write mentions. */
    fun markdown(): String = render({ it }) { label, link -> "[${label.replace(MARKDOWN) { "\\" + it.value }}]($link)" }

    /** The text as HTML, taken literally (no Markdown); null if nobody is linked in it. */
    fun html(): String? =
        if (userIds.isEmpty()) null else render(::escapeHtml) { label, link -> "<a href=\"$link\">${escapeHtml(label)}</a>" }

    private fun render(plain: (String) -> String, link: (label: String, url: String) -> String): String = buildString {
        var last = 0
        for (m in mentions) {
            // "@room" isn't a link; only the event's list of mentions makes it work.
            if (m.userId == EVERYONE) continue
            append(plain(text.substring(last, m.start)))
            append(link(text.substring(m.start, m.end), Mentions.linkTo(m.userId)))
            last = m.end
        }
        append(plain(text.substring(last)))
    }

    private companion object {
        val MARKDOWN = Regex("""[\\`*_{}\[\]()<>#+\-.!|~&]""")

        fun escapeHtml(s: String): String =
            s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("\n", "<br/>")
    }
}

/** Reading mentions in messages. */
object Mentions {
    private const val PREFIX = "https://matrix.to/#/"

    private val MARKDOWN_LINK = Regex("""\[((?:\\.|[^\\\]\n])+)]\(<?(https://matrix\.to/#/(?:@|%40)[^)>\s]+)>?\)""", RegexOption.IGNORE_CASE)
    private val HTML_LINK = Regex(
        """<a\s[^>]*?href\s*=\s*(["'])(https://matrix\.to/#/(?:@|%40)[^"']+)\1[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val TAG = Regex("<[^>]*>")
    private val ESCAPED = Regex("""\\([!-/:-@\[-`{-~])""")

    /** The link that stands for [userId] in a message. */
    fun linkTo(userId: String): String = PREFIX + buildString {
        for (byte in userId.toByteArray()) {
            val c = (byte.toInt() and 0xff).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "@:.-_=") append(c) else append("%%%02X".format(c.code))
        }
    }

    /** The person [url] links to, or null if it's any other link. */
    fun userIn(url: String): String? {
        if (!url.startsWith(PREFIX, ignoreCase = true)) return null
        val id = url.substring(PREFIX.length).substringBefore('?').substringBefore('/')
        // URLDecoder is for forms, where "+" is a space.
        val decoded = runCatching { URLDecoder.decode(id.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        return decoded.takeIf { it.startsWith("@") && ':' in it }
    }

    /**
     * [body] with mentions written as Markdown links ("[@Ana](https://matrix.to/…)")
     * as just the name. That's the plain-text version Nectar, Element X and
     * others send, and it isn't meant to be read.
     */
    fun readable(body: String): String =
        if (!body.contains(PREFIX, ignoreCase = true)) body
        else body.replace(MARKDOWN_LINK) { it.groupValues[1].replace(ESCAPED, "$1") }

    /** Whether a message naming [userIds], or everyone if [room], mentions [userId]. */
    fun include(userIds: List<String>, room: Boolean, userId: String): Boolean = room || userId in userIds

    /**
     * Whether "@room" reaches everyone in a chat on [network] (null: a plain
     * Matrix room). [advertised] is what the bridge itself says about this
     * room (see [BridgeLookup.everyoneMention][app.nectar.core.matrix.contacts.BridgeLookup.everyoneMention]).
     * Without that, only the networks whose bridges are known to pass it on
     * count: WhatsApp ("@all") and Slack ("@channel").
     */
    fun canReachEveryone(network: Network?, advertised: Boolean? = null): Boolean =
        network == null || (advertised ?: (network == Network.WhatsApp || network == Network.Slack))

    /** Where [body] names the people its HTML links to. */
    fun inMessage(body: MessageBody.Text): List<MentionSpan> {
        val html = Forwarding.withoutReplyFallback(body).html ?: return emptyList()
        if (!html.contains(PREFIX, ignoreCase = true)) return emptyList()
        var from = 0
        return HTML_LINK.findAll(html).mapNotNull { link ->
            val userId = userIn(unescape(link.groupValues[2])) ?: return@mapNotNull null
            val label = unescape(link.groupValues[3].replace(TAG, "")).trim()
            val at = if (label.isEmpty()) -1 else body.body.indexOf(label, from)
            if (at < 0) return@mapNotNull null
            from = at + label.length
            MentionSpan(at, from, userId)
        }.toList()
    }

    private fun unescape(html: String): String =
        html.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
            .replace("&nbsp;", "\u00a0").replace("&amp;", "&")
}
