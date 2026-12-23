package app.nectar.translation

import app.nectar.core.matrix.util.Links

/** Splits a message into what to translate and what to leave exactly as it was sent. */
internal object TranslationText {

    data class Piece(val text: String, val translate: Boolean)

    /**
     * [text] in order: each line's words on their own, so line breaks survive,
     * and links, spacing, numbers and emoji left alone. Joined back together
     * the pieces are always [text] itself.
     */
    fun pieces(text: String): List<Piece> {
        val out = ArrayList<Piece>()
        fun keep(s: String) {
            if (s.isEmpty()) return
            val last = out.lastOrNull()
            if (last != null && !last.translate) out[out.lastIndex] = Piece(last.text + s, false) else out += Piece(s, false)
        }
        fun words(s: String) {
            val body = s.trim()
            if (body.none(Char::isLetterOrSurrogateLetter)) return keep(s)
            val start = s.indexOf(body)
            keep(s.substring(0, start))
            out += Piece(body, true)
            keep(s.substring(start + body.length))
        }
        text.split('\n').forEachIndexed { i, line ->
            if (i > 0) keep("\n")
            var from = 0
            Links.findAll(line).forEach { link ->
                words(line.substring(from, link.range.first))
                keep(link.value)
                from = link.range.last + 1
            }
            words(line.substring(from))
        }
        return out
    }

    /** Only the words, for working out which language they are. Empty if there's nothing to translate. */
    fun words(text: String): String = pieces(text).filter { it.translate }.joinToString("\n") { it.text }
}

/** Letters outside the basic plane (rare Chinese characters) are pairs; emoji are too, but those aren't letters. */
private fun Char.isLetterOrSurrogateLetter(): Boolean = isLetter() || this in '\uD840'..'\uD888'
