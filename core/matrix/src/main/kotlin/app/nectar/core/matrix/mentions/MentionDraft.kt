package app.nectar.core.matrix.mentions

import java.text.Normalizer

/** An "@…" being typed: characters [start] until [end] of the text, [name] without the "@". */
data class MentionQuery(val start: Int, val end: Int, val name: String) {
    companion object {
        private const val MAX_LENGTH = 40

        /**
         * The mention being typed just before [cursor], if any. Names have spaces,
         * so it can too; once no one matches, there's nothing to suggest.
         */
        fun at(text: String, cursor: Int): MentionQuery? {
            if (cursor !in 1..text.length) return null
            for (i in cursor - 1 downTo maxOf(0, cursor - 1 - MAX_LENGTH)) {
                val c = text[i]
                if (c == '\n') return null
                if (c != '@') continue
                // Not the middle of an email address.
                if (i > 0 && !text[i - 1].isWhitespace() && text[i - 1] !in "([{\"'*_~") return null
                val name = text.substring(i + 1, cursor)
                if (name.isNotEmpty() && (name.first().isWhitespace() || name.last().isWhitespace())) return null
                return MentionQuery(i, cursor, name)
            }
            return null
        }
    }

    /** The [candidates] this could be, best first; equally good ones stay in order. */
    fun matches(candidates: List<MentionCandidate>, limit: Int = 25): List<MentionCandidate> {
        val wanted = simplify(name)
        if (wanted.isEmpty()) return candidates.take(limit)
        return candidates.mapNotNull { c -> rank(c, wanted)?.let { c to it } }.sortedBy { it.second }.take(limit).map { it.first }
    }

    private fun rank(candidate: MentionCandidate, wanted: String): Int? {
        // Everyone is listed by that name but written "@room"; either finds it.
        val name = if (candidate.isEveryone) "everyone room" else simplify(candidate.label.removePrefix("@"))
        // Bridges put the phone number or account last: "@whatsapp_61400000000:server".
        val id = candidate.userId.removePrefix("@").substringBefore(':').substringAfterLast('_').lowercase()
        return when {
            name.startsWith(wanted) -> 0
            name.split(' ', '-', '(').any { it.startsWith(wanted) } || " $wanted" in name -> 1
            id.startsWith(wanted) -> 2
            wanted.length > 1 && wanted in name -> 3
            else -> null
        }
    }

    private fun simplify(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
}

private val MARKS = Regex("\\p{Mn}+")

/**
 * Remembers who is mentioned where in a message box. The box itself only
 * holds text, so tell this about every change with [sync]: a mention moves
 * with the text around it, and stops being one when its own text is changed.
 */
class MentionDraft(initial: MentionText = MentionText("")) {
    var current: MentionText = initial
        private set

    /** The box now says [text], with the cursor at [cursor]. Harmless to repeat. */
    fun sync(text: String, cursor: Int = text.length) {
        val old = current.text
        if (text == old) return
        val shortest = minOf(old.length, text.length)
        // Typing and deleting leave the cursor where the change ended. That tells
        // which one of two identical names was deleted.
        val longestTail = minOf(shortest, (text.length - cursor).coerceAtLeast(0))
        var tail = 0
        while (tail < longestTail && old[old.length - 1 - tail] == text[text.length - 1 - tail]) tail++
        var head = 0
        while (head < shortest - tail && old[head] == text[head]) head++
        val shift = text.length - old.length
        current = MentionText(
            text,
            current.mentions.mapNotNull {
                when {
                    it.end <= head -> it
                    it.start >= old.length - tail -> it.copy(start = it.start + shift, end = it.end + shift)
                    else -> null
                }
            },
        )
    }

    /** Puts other content in the box, such as a message to edit. */
    fun load(content: MentionText) {
        current = content
    }

    /** Whether what [query] covers is already a mention. */
    fun isDone(query: MentionQuery): Boolean = current.mentions.any { it.start == query.start && it.end == query.end }

    /** Replaces [query] with a mention of [candidate]. Returns where the cursor goes in the new [current] text. */
    fun pick(query: MentionQuery, candidate: MentionCandidate): Int {
        val text = current.text
        val label = candidate.label
        val end = query.start + label.length
        val spaced = text.getOrNull(query.end)?.isWhitespace() == true
        sync(text.substring(0, query.start) + label + (if (spaced) "" else " ") + text.substring(query.end), end + if (spaced) 0 else 1)
        val others = current.mentions.filter { it.end <= query.start || it.start >= end }
        current = current.copy(mentions = (others + MentionSpan(query.start, end, candidate.userId)).sortedBy { it.start })
        return end + 1
    }
}
