package app.nectar.core.matrix.util

/** Web links in messages. */
object Links {
    private val URL = Regex("""https?://[^\s<>"')\]]+[^\s<>"')\].,;:!?]""", RegexOption.IGNORE_CASE)
    private val HREF = Regex("""<a\s[^>]*?href\s*=\s*["'](https?://[^"'\s]+)["']""", RegexOption.IGNORE_CASE)

    /** Matrix's own links: mentions and chat links, not something anyone shared. */
    private const val MENTION = "https://matrix.to/"

    /** Every http(s) link in [text], with its range. */
    fun findAll(text: String): List<MatchResult> = URL.findAll(text).toList()

    /** The different links shared in a message, including ones [html] hides behind words. */
    fun shared(text: String, html: String? = null): List<String> {
        val hidden = html?.let { HREF.findAll(it).map { m -> m.groupValues[1].replace("&amp;", "&") } }.orEmpty()
        return (findAll(text).map { it.value } + hidden)
            .filterNot { it.startsWith(MENTION, ignoreCase = true) }
            // "https://a.au" in the text is often "https://a.au/" in the HTML.
            .distinctBy { it.trimEnd('/') }
    }
}
