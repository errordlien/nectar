package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.search.SearchQuery

/** One emoji, its English name, and other words people look for it by. */
data class Emoji(val text: String, val name: String, val words: String)

data class EmojiGroup(val name: String, val emoji: List<Emoji>)

/** Every emoji the reaction pickers offer, in the usual order. */
object EmojiCatalog {
    /** Reads a file of a few thousand lines the first time, so not on the main thread. */
    val groups: List<EmojiGroup> by lazy {
        val file = checkNotNull(EmojiCatalog::class.java.getResourceAsStream("/app/nectar/emoji.txt")) { "The emoji list is missing" }
        file.bufferedReader(Charsets.UTF_8).useLines(::parse)
    }

    internal fun parse(lines: Sequence<String>): List<EmojiGroup> {
        val groups = mutableListOf<Pair<String, MutableList<Emoji>>>()
        for (line in lines) {
            if (line.startsWith("# ")) {
                groups += line.drop(2) to mutableListOf()
            } else if ('\t' in line) {
                val (emoji, name, words) = line.split('\t') + ""
                groups.last().second += Emoji(emoji, name, words)
            }
        }
        return groups.map { (name, emoji) -> EmojiGroup(name, emoji) }
    }

    /** [groups] narrowed to what [query] finds and [rules] let through. Groups left empty are dropped. */
    fun find(query: String, rules: ReactionRules = ReactionRules.ANY, groups: List<EmojiGroup> = this.groups): List<EmojiGroup> {
        val typed = query.trim()
        fun matches(e: Emoji) = typed.isEmpty() || ReactionRules.bare(e.text) == ReactionRules.bare(typed) ||
            SearchQuery.words(typed).isNotEmpty() && SearchQuery.matches("${e.name} ${e.words}", typed)
        return groups.mapNotNull { g ->
            g.emoji.filter { rules.allows(it.text) && matches(it) }.takeIf { it.isNotEmpty() }?.let { g.copy(emoji = it) }
        }
    }
}
