package app.nectar.share

import android.content.Context
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.contacts.ChatListGrouping
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.share.ShareRanking
import app.nectar.core.matrix.share.ShareSuggestion
import app.nectar.shortcuts.ChatShortcuts
import java.util.concurrent.TimeUnit

/**
 * Keeps Android's share sheet offering the people you share with most, like
 * WhatsApp and Signal do (Direct Share).
 */
object DirectShare {
    /** Android shows a row of about four to eight; more only crowds out recent chats in the launcher menu. */
    const val LIMIT = 8

    /** Chat list rows to rank: every room the list has loaded, plus favourites (their own stream). */
    fun items(session: MatrixSession, mergeContacts: Boolean): List<ChatListItem> {
        val loaded = session.rooms.state.value.rooms
        val seen = loaded.mapTo(HashSet()) { it.roomId }
        val rooms = loaded + session.rooms.favourites.value.filter { it.roomId !in seen }
        return ChatListGrouping.group(rooms, session.contacts.state.value, mergeContacts)
    }

    fun suggestions(context: Context, items: List<ChatListItem>, limit: Int = LIMIT): List<ShareSuggestion> =
        ShareRanking.rank(items, ShareHistory.get(context).stats(), System.currentTimeMillis(), limit)

    /**
     * Publishes the current top share targets. Skips the work (avatar
     * downloads, icon rendering) when the set hasn't changed in the last day,
     * unless [force] is set (you just shared, so the order changed).
     */
    suspend fun publish(context: Context, session: MatrixSession, mergeContacts: Boolean, force: Boolean = false) {
        val ranked = suggestions(context, items(session, mergeContacts))
        if (ranked.isEmpty()) return
        val history = ShareHistory.get(context)
        val signature = ranked.joinToString(",") { it.roomId }
        val now = System.currentTimeMillis()
        val last = history.published
        if (!force && last != null && last.first == signature && now - last.second < TimeUnit.DAYS.toMillis(1)) return
        val targets = ranked.map { s ->
            val room = s.item.rooms.firstOrNull { it.roomId == s.roomId } ?: s.item.primary
            ChatShortcuts.Target(
                roomId = s.roomId,
                name = s.item.name,
                avatarUrl = s.item.avatarUrl,
                network = s.item.network(s.roomId) ?: Network.forRoom(room, session.userId),
                accountId = session.userId,
            )
        }
        ChatShortcuts.publishShareTargets(context, session.media, targets)
        history.published = signature to now
    }
}
