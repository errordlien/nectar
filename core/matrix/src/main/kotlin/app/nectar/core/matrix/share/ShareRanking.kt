package app.nectar.core.matrix.share

import app.nectar.core.matrix.contacts.ChatListItem
import kotlin.math.pow

/**
 * How often you've shared into a chat from another app. [score] is a count
 * that fades over time (see [ShareRanking.HALF_LIFE_MILLIS]), so someone you
 * shared with a lot last year drops below someone you share with every week.
 */
data class ShareStat(val score: Double, val lastAtMillis: Long) {
    /** `score|lastAt`, for SharedPreferences. */
    fun encode(): String = "$score|$lastAtMillis"

    companion object {
        fun decode(raw: String?): ShareStat? {
            val parts = raw?.split('|') ?: return null
            if (parts.size != 2) return null
            val score = parts[0].toDoubleOrNull() ?: return null
            val at = parts[1].toLongOrNull() ?: return null
            return ShareStat(score, at)
        }
    }
}

/** A chat suggested as a share target, and the room a share to it lands in. */
data class ShareSuggestion(val item: ChatListItem, val roomId: String, val score: Double)

/**
 * Picks the people and groups offered first when you share into Nectar: in
 * Android's share sheet (Direct Share) and at the top of Nectar's own picker.
 *
 * Order: chats you share into most (fading with time), then favourites, then
 * your most recent one-to-one chats, so the row isn't empty before you've
 * shared anything.
 */
object ShareRanking {
    /** A share counts half as much after two weeks. */
    const val HALF_LIFE_MILLIS: Long = 14L * 24 * 60 * 60 * 1000

    /** [stat]'s score as of [nowMillis]. */
    fun current(stat: ShareStat?, nowMillis: Long): Double {
        if (stat == null) return 0.0
        val age = (nowMillis - stat.lastAtMillis).coerceAtLeast(0L)
        return stat.score * 0.5.pow(age.toDouble() / HALF_LIFE_MILLIS)
    }

    /** [previous] after one more share at [nowMillis]. */
    fun record(previous: ShareStat?, nowMillis: Long): ShareStat =
        ShareStat(current(previous, nowMillis) + 1.0, nowMillis)

    /**
     * Up to [limit] suggestions from [items] (chat list rows, most recent
     * first). A linked contact is one row; its score adds up its rooms, and a
     * share to it goes to the room you used most, else its most recent one.
     */
    fun rank(
        items: List<ChatListItem>,
        stats: Map<String, ShareStat>,
        nowMillis: Long,
        limit: Int,
    ): List<ShareSuggestion> {
        if (limit <= 0) return emptyList()
        val usable = items.filterNot { it.primary.isInvite }
        val scored = usable.map { item ->
            val perRoom = item.rooms.map { it.roomId to current(stats[it.roomId], nowMillis) }
            val best = perRoom.maxByOrNull { it.second }?.takeIf { it.second > 0.0 }?.first
            ShareSuggestion(item, best ?: item.primary.roomId, perRoom.sumOf { it.second })
        }
        val shared = scored.filter { it.score >= MIN_SCORE }.sortedByDescending { it.score }
        val favourites = scored.filter { s -> s.item.rooms.any { it.isFavourite } }
        val direct = scored.filter { s -> s.item.person != null || s.item.primary.isDirect || s.item.primary.dmPartner != null }
        val out = LinkedHashMap<String, ShareSuggestion>()
        for (s in shared + favourites + direct) {
            if (out.size >= limit) break
            out.putIfAbsent(s.item.key, s)
        }
        return out.values.toList()
    }

    /** Below this a chat has effectively not been shared to (one share, months ago). */
    private const val MIN_SCORE = 0.05
}
