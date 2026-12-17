package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.rooms.RoomHero
import app.nectar.core.matrix.rooms.RoomSummary
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatListOrderingTest {

    private fun room(
        id: String,
        name: String = id,
        partner: String? = null,
        unread: Int = 0,
        mentions: Int = 0,
        ts: Long? = null,
        invite: Boolean = false,
        bot: String? = null,
    ) = RoomSummary(
        roomId = id, name = name, avatarUrl = null, isDirect = partner != null, isInvite = invite, isFavourite = false,
        heroIds = listOfNotNull(partner),
        heroes = listOfNotNull(partner?.let { RoomHero(it, null, null) }),
        serviceMemberIds = listOfNotNull(bot),
        lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = ts,
        unreadMessages = unread, unreadMentions = mentions, isMarkedUnread = false,
    )

    private fun item(room: RoomSummary) = ChatListItem(room.roomId, listOf(room), null)
    private val me = "@me:hs"
    private val uk = Locale.UK

    // Arrives most recent first, as the SDK gives it.
    private val recent = listOf(
        item(room("!1", "zoe", ts = 400)),
        item(room("!2", "#general", ts = 300, unread = 2)),
        item(room("!3", "Bob", ts = 200, mentions = 1, unread = 1)),
        item(room("!4", "alice", ts = 100)),
    )

    @Test fun `recent keeps the sdk order`() {
        assertEquals(recent, ChatListOrdering.sort(recent, ChatListSort.Recent, uk))
    }

    @Test fun `alphabetical ignores case and leading symbols`() {
        val names = ChatListOrdering.sort(recent, ChatListSort.NameAscending, uk).map { it.name }
        assertEquals(listOf("alice", "Bob", "#general", "zoe"), names)
        val reversed = ChatListOrdering.sort(recent, ChatListSort.NameDescending, uk).map { it.name }
        assertEquals(listOf("zoe", "#general", "Bob", "alice"), reversed)
    }

    @Test fun `names without letters sort last`() {
        val items = listOf(item(room("!e", "🙂🙂")), item(room("!a", "Amy")))
        assertEquals(listOf("Amy", "🙂🙂"), ChatListOrdering.sort(items, ChatListSort.NameAscending, uk).map { it.name })
    }

    @Test fun `unread first puts mentions on top then keeps recency`() {
        val ids = ChatListOrdering.sort(recent, ChatListSort.Unread, uk).map { it.key }
        assertEquals(listOf("!3", "!2", "!1", "!4"), ids)
    }

    @Test fun `oldest first reverses activity and sinks empty rooms`() {
        val items = recent + item(room("!empty", "empty"))
        val ids = ChatListOrdering.sort(items, ChatListSort.Oldest, uk).map { it.key }
        assertEquals(listOf("!4", "!3", "!2", "!1", "!empty"), ids)
    }

    @Test fun `invites stay on top when sorting by name`() {
        val items = recent + item(room("!inv", "zzz", invite = true))
        assertEquals("!inv", ChatListOrdering.sort(items, ChatListSort.NameAscending, uk).first().key)
    }

    @Test fun `bridge filter matches room bridges, linked people and plain matrix`() {
        val wa = Identity("@whatsapp_1:hs", Network.WhatsApp, "Alex", null, setOf("tel:+61400123456"), listOf("!wa"))
        val sig = Identity("@signal_1:hs", Network.Signal, "Alex", null, setOf("tel:+61400123456"), listOf("!sig"))
        val contacts = ContactGraph.build(listOf(wa, sig), MergeDecisions())
        val rooms = listOf(
            room("!sig", partner = sig.userId, ts = 5),
            room("!wa", partner = wa.userId, ts = 4),
            room("!tg", name = "TG group", bot = "@telegrambot:hs", ts = 3),
            room("!mx", name = "Matrix room", partner = "@friend:matrix.org", ts = 2),
        )
        val items = ChatListGrouping.group(rooms, contacts)
        val keys = { n: Network? -> ChatListOrdering.filter(items, n, me).map { it.key } }
        assertEquals(items.map { it.key }, keys(null))
        assertEquals(listOf("person:${sig.userId}"), keys(Network.WhatsApp))
        assertEquals(listOf("!tg"), keys(Network.Telegram))
        assertEquals(listOf("!mx"), keys(Network.Matrix))
        assertEquals(
            listOf(Network.Matrix, Network.WhatsApp, Network.Signal, Network.Telegram),
            ChatListOrdering.availableNetworks(items, me),
        )
    }
}
