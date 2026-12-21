package app.nectar.core.matrix.util

/**
 * Turns typed emoticons such as `:P` or `:)` into emoji in the composer, the
 * way most messaging apps do.
 *
 * Only a whole word is converted, so emoticon-looking bits of URLs, times,
 * paths or `C:\` stay as typed. Nothing inside Markdown code (`` `x` `` or a
 * ``` block) is touched.
 */
object Emoticons {

    /** Emoticon → emoji. Longest first doesn't matter: only whole words match. */
    val MAP: Map<String, String> = linkedMapOf(
        ":)" to "🙂", ":-)" to "🙂", "(:" to "🙂",
        ":(" to "🙁", ":-(" to "🙁",
        ":D" to "😃", ":-D" to "😃",
        "xD" to "😆", "XD" to "😆",
        ":P" to "😛", ":-P" to "😛", ":p" to "😛", ":-p" to "😛",
        ";)" to "😉", ";-)" to "😉",
        ";P" to "😜", ";p" to "😜", ";-P" to "😜",
        ":O" to "😮", ":o" to "😮", ":-O" to "😮", ":-o" to "😮",
        ":'(" to "😢", ":'-(" to "😢",
        ":'D" to "😂", ":')" to "🥲",
        ":*" to "😘", ":-*" to "😘",
        ":|" to "😐", ":-|" to "😐",
        ":/" to "😕", ":-/" to "😕", ":\\" to "😕",
        ">:(" to "😠", ">:-(" to "😠",
        "D:" to "😧",
        "^_^" to "😊", "^^" to "😊",
        "-_-" to "😑",
        "o_O" to "😳", "O_o" to "😳",
        "<3" to "❤️", "</3" to "💔",
    )

    /**
     * Call after each edit. If the character just typed (before [cursor]) is
     * whitespace and the word before it is an emoticon, returns the text with
     * that word replaced and the cursor moved to match. Null when nothing changes.
     */
    fun afterTyping(text: String, cursor: Int): Pair<String, Int>? {
        if (cursor < 2 || cursor > text.length || !text[cursor - 1].isWhitespace()) return null
        val end = cursor - 1
        return replaceWordEndingAt(text, end)?.let { (out, delta) -> out to cursor + delta }
    }

    /**
     * For text fields that don't expose the cursor: if [new] is [old] with one
     * character typed and that character is whitespace, converts the word
     * before it. Null when nothing changes.
     */
    fun afterEdit(old: String, new: String): String? {
        if (new.length != old.length + 1) return null
        var i = 0
        while (i < old.length && old[i] == new[i]) i++
        if (new.substring(i + 1) != old.substring(i)) return null
        return afterTyping(new, i + 1)?.first
    }

    /**
     * For sending: converts an emoticon at the very end of [text] (the one
     * that never got a space after it). Everything else was already handled
     * while typing, or deliberately left alone.
     */
    fun finish(text: String): String {
        val end = text.trimEnd().length
        return replaceWordEndingAt(text, end)?.first ?: text
    }

    /** Converts every emoticon word in [text], skipping code. */
    fun convertAll(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (text[i].isWhitespace()) {
                sb.append(text[i]); i++; continue
            }
            var j = i
            while (j < text.length && !text[j].isWhitespace()) j++
            val word = text.substring(i, j)
            sb.append(MAP[word]?.takeIf { !inCode(text, i) } ?: word)
            i = j
        }
        return sb.toString()
    }

    /** Replaces the word that ends at [end] (exclusive); returns the text and the length change. */
    private fun replaceWordEndingAt(text: String, end: Int): Pair<String, Int>? {
        if (end <= 0) return null
        var start = end
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        val word = text.substring(start, end)
        val emoji = MAP[word] ?: return null
        if (inCode(text, start)) return null
        return (text.substring(0, start) + emoji + text.substring(end)) to (emoji.length - word.length)
    }

    /** True when [pos] is inside a Markdown code block or an inline code span. */
    internal fun inCode(text: String, pos: Int): Boolean {
        val before = text.substring(0, pos)
        val fences = Regex("```").findAll(before).count()
        if (fences % 2 == 1) return true
        // Inline code: an odd number of single backticks on this line, outside fences.
        val line = before.substringAfterLast('\n').replace("```", "")
        return line.count { it == '`' } % 2 == 1
    }
}
