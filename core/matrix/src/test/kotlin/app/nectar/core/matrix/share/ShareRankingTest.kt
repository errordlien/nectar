package app.nectar.core.matrix.share

import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.rooms.RoomHero
import app.nectar.core.matrix.rooms.RoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareRankingTest {

    private fun room(id: String, partner: String? = null, favourite: Boolean = false, invite: Boolean = false) = RoomSummary(
        roomId = id, name = id, avatarUrl = null, isDirect = partner != null, isInvite = invite, isFavourite = favourite,
        heroIds = listOfNotNull(partner),
        heroes = listOfNotNull(partner?.let { RoomHero(it, null, null) }),
        lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = null,
        unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false,
    )

    private fun item(vararg rooms: RoomSummary) = ChatListItem(rooms.first().roomId, rooms.toList(), null)

    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000 * day

    @Test
    fun scoreHalvesEveryHalfLife() {
        val stat = ShareStat(4.0, now)
        assertEquals(4.0, ShareRanking.current(stat, now), 1e-9)
        assertEquals(2.0, ShareRanking.current(stat, now + ShareRanking.HALF_LIFE_MILLIS), 1e-9)
        assertEquals(0.0, ShareRanking.current(null, now), 1e-9)
    }

    @Test
    fun recordAddsOneToTheFadedScore() {
        val once = ShareRanking.record(null, now)
        assertEquals(1.0, once.score, 1e-9)
        val later = ShareRanking.record(once, now + ShareRanking.HALF_LIFE_MILLIS)
        assertEquals(1.5, later.score, 1e-9)
        assertEquals(now + ShareRanking.HALF_LIFE_MILLIS, later.lastAtMillis)
    }

    @Test
    fun encodesRoundTrip() {
        val stat = ShareStat(2.25, 123L)
        assertEquals(stat, ShareStat.decode(stat.encode()))
        assertNull(ShareStat.decode("junk"))
        assertNull(ShareStat.decode(null))
    }

    @Test
    fun mostSharedFirstThenFavouritesThenDirectChats() {
        val items = listOf(
            item(room("!dm1", partner = "@a:hs")),
            item(room("!group")),
            item(room("!fav", favourite = true)),
            item(room("!dm2", partner = "@b:hs")),
            item(room("!inv", partner = "@c:hs", invite = true)),
        )
        val stats = mapOf(
            "!dm2" to ShareStat(3.0, now),
            "!group" to ShareStat(1.0, now - day),
        )
        val ranked = ShareRanking.rank(items, stats, now, limit = 10).map { it.roomId }
        assertEquals(listOf("!dm2", "!group", "!fav", "!dm1"), ranked)
    }

    @Test
    fun respectsLimit() {
        val items = (1..10).map { item(room("!r$it", partner = "@u$it:hs")) }
        assertEquals(4, ShareRanking.rank(items, emptyMap(), now, limit = 4).size)
        assertEquals(0, ShareRanking.rank(items, emptyMap(), now, limit = 0).size)
    }

    @Test
    fun linkedContactAddsUpRoomsAndUsesTheirMostSharedRoom() {
        val linked = item(room("!wa", partner = "@wa_1:hs"), room("!sig", partner = "@sig_1:hs"))
        val other = item(room("!x", partner = "@x:hs"))
        val stats = mapOf(
            "!wa" to ShareStat(1.0, now),
            "!sig" to ShareStat(1.5, now),
            "!x" to ShareStat(2.0, now),
        )
        val ranked = ShareRanking.rank(listOf(other, linked), stats, now, limit = 5)
        assertEquals(listOf("!sig", "!x"), ranked.map { it.roomId })
        assertEquals(2.5, ranked.first().score, 1e-9)
    }

    @Test
    fun oldSharesFadeOut() {
        val items = listOf(item(room("!old")), item(room("!new")))
        val stats = mapOf(
            "!old" to ShareStat(10.0, now - 200 * day),
            "!new" to ShareStat(1.0, now),
        )
        // Group chats only show up once shared into; the faded one drops out entirely.
        assertEquals(listOf("!new"), ShareRanking.rank(items, stats, now, limit = 5).map { it.roomId })
    }
}
