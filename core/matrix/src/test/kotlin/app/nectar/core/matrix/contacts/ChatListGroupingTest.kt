package app.nectar.core.matrix.contacts

import app.nectar.core.matrix.rooms.RoomHero
import app.nectar.core.matrix.rooms.RoomSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatListGroupingTest {

    private fun room(id: String, partner: String?, unread: Int = 0, direct: Boolean = partner != null) = RoomSummary(
        roomId = id, name = id, avatarUrl = null, isDirect = direct, isInvite = false, isFavourite = false,
        heroIds = listOfNotNull(partner),
        heroes = listOfNotNull(partner?.let { RoomHero(it, null, null) }),
        lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = null,
        unreadMessages = unread, unreadMentions = 0, isMarkedUnread = false,
    )

    private val wa = Identity("@whatsapp_61400123456:hs", Network.WhatsApp, "Alex", null, setOf("tel:+61400123456"), listOf("!wa"))
    private val sig = Identity("@signal_1:hs", Network.Signal, "Alex", null, setOf("tel:+61400123456"), listOf("!sig"))
    private val contacts = ContactGraph.build(listOf(wa, sig), MergeDecisions())

    @Test fun `a merged person collapses into one row at their newest room`() {
        val rooms = listOf(
            room("!group", null),
            room("!sig", sig.userId, unread = 2),
            room("!other", "@bob:hs"),
            room("!wa", wa.userId, unread = 1),
        )
        val items = ChatListGrouping.group(rooms, contacts)
        assertEquals(listOf("!group", "person:${sig.userId}", "!other"), items.map { it.key })
        val alex = items[1]
        assertEquals(listOf("!sig", "!wa"), alex.rooms.map { it.roomId })
        assertEquals(3, alex.unreadMessages)
        assertEquals("Alex", alex.name)
        assertEquals(Network.WhatsApp, alex.network("!wa"))
        assertNull(items[2].person)
    }

    @Test fun `merging can be turned off`() {
        val rooms = listOf(room("!sig", sig.userId), room("!wa", wa.userId))
        assertEquals(2, ChatListGrouping.group(rooms, contacts, mergeEnabled = false).size)
    }

    @Test fun `dm partner ignores bridge bots`() {
        val r = room("!wa", wa.userId).copy(
            heroes = listOf(RoomHero(wa.userId, null, null), RoomHero("@whatsappbot:hs", null, null)),
        )
        assertEquals(wa.userId, r.dmPartner?.userId)
        val svc = room("!x", "@a:hs").copy(
            heroes = listOf(RoomHero("@a:hs", null, null), RoomHero("@relay:hs", null, null)),
            serviceMemberIds = listOf("@relay:hs"),
        )
        assertEquals("@a:hs", svc.dmPartner?.userId)
        assertNull(room("!g", null).dmPartner)
    }

    @Test fun `bridged chats not flagged direct still count as one-to-one`() {
        val portal = room("!wa", wa.userId, direct = false).copy(
            heroes = listOf(RoomHero(wa.userId, null, null), RoomHero("@whatsappbot:hs", null, null)),
            joinedMembers = 3,
        )
        assertEquals(wa.userId, portal.dmPartner?.userId)
        // Unknown member count: don't guess.
        assertNull(room("!wa", wa.userId, direct = false).dmPartner)
        // A real group with two other people.
        val group = room("!g", null, direct = false).copy(
            heroes = listOf(RoomHero("@a:hs", null, null), RoomHero("@b:hs", null, null)),
            joinedMembers = 3,
        )
        assertNull(group.dmPartner)
        // Bigger rooms never count, even if heroes only name one person.
        assertNull(room("!big", "@a:hs", direct = false).copy(joinedMembers = 12).dmPartner)
    }

    @Test fun `undirected bridged chats group into the person`() {
        val rooms = listOf(
            room("!sig", sig.userId, direct = false).copy(joinedMembers = 2),
            room("!wa", wa.userId),
        )
        assertEquals(listOf("person:${sig.userId}"), ChatListGrouping.group(rooms, contacts).map { it.key })
    }

    @Test fun `named bridged DMs with no heroes need a member lookup`() {
        // Synapse sends no heroes for named rooms: just the count.
        val named = room("!wa", null, direct = true).copy(joinedMembers = 3)
        assertNull(named.dmPartner)
        assertEquals(true, named.needsMemberLookup)
        // Heroes that are only the bridge bot don't count as knowing the partner.
        val botOnly = named.copy(heroes = listOf(RoomHero("@whatsappbot:hs", null, null)))
        assertEquals(true, botOnly.needsMemberLookup)
        // Partner known from heroes, or a big room: no lookup.
        assertEquals(false, room("!sig", sig.userId).copy(joinedMembers = 2).needsMemberLookup)
        assertEquals(false, room("!big", null, direct = false).copy(joinedMembers = 40).needsMemberLookup)
        assertEquals(false, named.copy(isInvite = true).needsMemberLookup)
    }
}
