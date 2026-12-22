package app.nectar.core.matrix.search

/**
 * Turns what someone types into queries for the SDK's message index, and finds
 * the matching words again for highlighting. Every word has to appear, in any
 * order, and matches from its start: "din sat" finds "Dinner on Saturday".
 */
object SearchQuery {
    /** Anything shorter matches nearly every message. */
    private const val MIN_LETTERS = 2

    /** The index drops words over 40 bytes, so longer prefixes could never match. */
    private const val MAX_WORD_BYTES = 30

    /**
     * Sorts after practically every letter (the last CJK ideograph block) and
     * still counts as one, so the index's word splitter keeps it.
     */
    private val LAST_LETTER = String(Character.toChars(0x3134A))

    /** Lower-cased words of [text], split the way the index does (anything but letters and digits). */
    fun words(text: String): List<String> = wordRanges(text).map { text.substring(it.first, it.last + 1).lowercase() }

    fun isSearchable(query: String): Boolean =
        words(query).sumOf { it.codePointCount(0, it.length) } >= MIN_LETTERS

    /**
     * Index query matching word prefixes. The index has no prefix operator for
     * single words, but a range from "din" up to "din" + [LAST_LETTER] is one.
     */
    fun prefixQuery(query: String): String =
        words(query).joinToString(" ") { word -> shorten(word).let { "+body:[$it TO $it$LAST_LETTER}" } }

    /** Whole words only: the fallback should an SDK update stop accepting [prefixQuery]. */
    fun wholeWordQuery(query: String): String = words(query).joinToString(" ") { "+\"${shorten(it)}\"" }

    /** Whether every word of [query] starts a word in [text], as the index and [highlights] match. */
    fun matches(text: String, query: String): Boolean {
        val found = words(text)
        return words(query).all { wanted -> found.any { it.startsWith(wanted) } }
    }

    /** The parts of [text] that [query] matched, for highlighting. */
    fun highlights(text: String, query: String): List<IntRange> {
        val wanted = words(query)
        return wordRanges(text).mapNotNull { range ->
            val length = wanted
                .filter { text.regionMatches(range.first, it, 0, it.length, ignoreCase = true) && it.length <= range.count() }
                .maxOfOrNull { it.length } ?: return@mapNotNull null
            range.first until range.first + length
        }
    }

    /** One line of [text] around the first match, so a hit deep in a long message is visible. */
    fun snippet(text: String, query: String, maxLength: Int = 160): String {
        val line = text.trim().replace(WHITESPACE, " ")
        val match = highlights(line, query).firstOrNull()?.first ?: 0
        // Keep some words before the match for context.
        var start = if (match > LEAD) line.indexOf(' ', match - LEAD) + 1 else 0
        if (start > match || start == 0 && match > LEAD) start = match
        var end = (start + maxLength).coerceAtMost(line.length)
        // Never cut an emoji in half.
        if (end < line.length && Character.isLowSurrogate(line[end])) end--
        return (if (start > 0) "…" else "") + line.substring(start, end).trimEnd() + (if (end < line.length) "…" else "")
    }

    private fun wordRanges(text: String): List<IntRange> = buildList {
        var start = -1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isWordCharacter(cp)) {
                if (start < 0) start = i
            } else if (start >= 0) {
                add(start until i)
                start = -1
            }
            i += Character.charCount(cp)
        }
        if (start >= 0) add(start until text.length)
    }

    /** Rust's `char::is_alphanumeric`, which the index splits on. */
    private fun isWordCharacter(codePoint: Int): Boolean = Character.isAlphabetic(codePoint) ||
        when (Character.getType(codePoint).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }

    private fun shorten(word: String): String {
        var end = word.length
        while (word.substring(0, end).encodeToByteArray().size > MAX_WORD_BYTES) end = word.offsetByCodePoints(end, -1)
        return word.substring(0, end)
    }

    private const val LEAD = 40
    private val WHITESPACE = Regex("\\s+")
}
