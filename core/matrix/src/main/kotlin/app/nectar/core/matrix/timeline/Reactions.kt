package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.media.MediaRef

/** Everyone who reacted to a message with the same emoji. */
data class ReactionGroup(
    val key: String,
    val count: Int,
    val reactedByMe: Boolean,
    /** Who reacted, earliest first. */
    val senders: List<String> = emptyList(),
) {
    /** The picture of a network's own emoji (Discord, Slack, Telegram…), which bridges send instead of text. */
    val picture: MediaRef? get() = if (key.startsWith("mxc://")) MediaRef.fromMxcUrl(key) else null

    /** [key] where only text fits. */
    val text: String get() = if (picture != null) "▫️" else key

    /** "You, Sam and 2 others", given the [names] of the first few of [senders]. */
    fun who(names: List<String>): String {
        val others = count - names.size
        val all = if (others > 0) names + (if (others == 1) "1 other" else "$others others") else names
        return if (all.size < 2) all.joinToString() else all.dropLast(1).joinToString() + " and " + all.last()
    }
}

/** Which reactions reach the people in a chat, as its bridge tells it. */
data class ReactionRules(
    /** False if the bridge says it doesn't pass reactions on. */
    val passedOn: Boolean = true,
    /** The only emoji the network takes, without [VARIATION] marks; null for any. */
    private val only: Set<String>? = null,
) {
    fun allows(emoji: String): Boolean = only == null || bare(emoji) in only

    companion object {
        val ANY = ReactionRules()

        /** Asks for the coloured form of a character. Apps disagree on when to write it. */
        private const val VARIATION = "\uFE0F"

        fun bare(emoji: String): String = emoji.replace(VARIATION, "")

        /** Rules from the emoji a bridge lists, where an empty list means any. */
        fun of(passedOn: Boolean, allowed: Collection<String>): ReactionRules =
            ReactionRules(passedOn, allowed.mapTo(HashSet(), ::bare).takeIf { it.isNotEmpty() })
    }
}
