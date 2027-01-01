package app.nectar.core.matrix.spaces

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.ChatListItem
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.SpaceBridge
import app.nectar.core.matrix.rooms.RoomSummary
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceTreeTest {

    private fun top(id: String, vararg children: String, name: String = id) = ListedSpace(id, name, null, true, children.toList())
    private fun sub(id: String, vararg children: String, name: String = id) = ListedSpace(id, name, null, false, children.toList())

    private fun room(id: String, unread: Int = 0, mentions: Int = 0, muted: Boolean = false) = RoomSummary(
        roomId = id, name = id, avatarUrl = null, isDirect = false, isInvite = false, isFavourite = false, heroIds = emptyList(),
        lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = null, unreadMessages = unread,
        unreadMentions = mentions, isMarkedUnread = false, isMuted = muted,
    )

    private fun account(network: Network, login: String = "1") = SpaceBridge(network, "bot|$login")

    private fun item(vararg rooms: RoomSummary) = ChatListItem(rooms.first().roomId, rooms.toList(), null)

    @Test
    fun `sub-spaces go under the space listed before them`() {
        val tree = SpaceTree.build(
            // The SDK lists a sub-space among its parent's children, and itself among what's below it.
            listOf(top("work", "a", "site"), sub("site", "b", "deep", "c", "site"), top("home", "d")),
            editable = setOf("work", "site"),
            bridges = emptyMap(),
        )
        assertEquals(listOf("work", "home"), tree.map { it.id })
        assertEquals(setOf("a"), tree[0].roomIds)
        assertEquals(listOf("site"), tree[0].subspaces.map { it.id })
        assertEquals(setOf("a", "b", "deep", "c"), tree[0].allRoomIds)
        assertTrue(tree[0].canEdit && tree[0].subspaces[0].canEdit)
        assertFalse(tree[1].canEdit)
        assertEquals("work", SpaceTree.parentOf(tree, "site")?.id)
        assertNull(SpaceTree.parentOf(tree, "work"))
        assertEquals("site", SpaceTree.find(tree, "site")?.id)
    }

    @Test
    fun `a bridge's spaces can't be changed, nor what's inside them`() {
        val tree = SpaceTree.build(listOf(top("wa", "community"), sub("community", "a")), setOf("wa", "community"), mapOf("wa" to account(Network.WhatsApp)))
        assertTrue(tree[0].fromBridge && tree[0].subspaces[0].fromBridge)
        assertFalse(tree[0].canEdit || tree[0].subspaces[0].canEdit)
    }

    @Test
    fun `yours come before the bridges', by name`() {
        val tree = SpaceTree.build(
            listOf(top("1", name = "WhatsApp"), top("2", name = "work"), sub("3", name = "b"), sub("4", name = "A"), top("5", name = "Home")),
            emptySet(),
            mapOf("1" to account(Network.WhatsApp)),
        )
        val sorted = SpaceTree.sort(tree)
        assertEquals(listOf("Home", "work", "WhatsApp"), sorted.map { it.name })
        assertEquals(listOf("A", "b"), sorted[1].subspaces.map { it.name })
    }

    @Test
    fun `a bridge's list of all your chats isn't shown beside its network`() {
        val tree = SpaceTree.build(
            listOf(top("family", "a"), top("wa", "a", "club"), sub("club", "b"), top("sig", "c")),
            emptySet(),
            mapOf("wa" to account(Network.WhatsApp), "club" to SpaceBridge(Network.WhatsApp, null), "sig" to account(Network.Signal)),
        )
        val split = SpaceTree.besideNetworks(tree, listOf(Network.WhatsApp, Network.Signal))
        assertEquals(listOf("family"), split.own.map { it.id })
        assertEquals(mapOf(Network.WhatsApp to listOf("club")), split.inNetwork.mapValues { (_, s) -> s.map { it.id } })
        // A community whose network isn't listed still shows somewhere.
        assertEquals(listOf("family", "club"), SpaceTree.besideNetworks(tree, listOf(Network.Signal)).own.map { it.id })
    }

    @Test
    fun `several accounts on a network are told apart, before its groups`() {
        fun tree(second: String) = SpaceTree.build(
            listOf(top("home", "a", "club"), sub("club", "b"), top("work", "c")),
            emptySet(),
            mapOf("home" to account(Network.WhatsApp), "club" to SpaceBridge(Network.WhatsApp, null), "work" to account(Network.WhatsApp, second)),
        )
        fun shown(second: String) = SpaceTree.besideNetworks(tree(second), listOf(Network.WhatsApp)).inNetwork[Network.WhatsApp].orEmpty().map { it.id }
        assertEquals(listOf("home", "work", "club"), shown("2"))
        // One account's older space, left behind by the bridge.
        assertEquals(listOf("club"), shown("1"))
    }

    @Test
    fun `knows what a bridge's space is for`() {
        fun parse(vararg events: String) = BridgeLookup.parseSpaceBridge(JSONArray(events.joinToString(",", "[", "]")), "x")
        fun made(by: String) = """{"type":"m.room.create","state_key":"","sender":"$by","content":{"type":"m.space"}}"""
        fun info(channel: String) =
            """{"type":"m.bridge","state_key":"","content":{"bridgebot":"@whatsappbot:x","protocol":{"id":"whatsapp"},"channel":$channel}}"""
        val bot = made("@whatsappbot:x")
        assertEquals(
            SpaceBridge(Network.WhatsApp, "@whatsappbot:x|614"),
            parse(bot, info("""{"id":"__personal_filtering_space__","fi.mau.receiver":"614"}""")),
        )
        assertEquals(SpaceBridge(Network.WhatsApp, null), parse(bot, info("""{"id":"123@g.us"}""")))
        // mautrix-discord's "Discord" space has no bridge info.
        assertEquals(SpaceBridge(Network.Discord, "@discordbot:x"), parse(made("@discordbot:x")))
        assertNull(parse(made("@me:x")))
        assertNull(parse(made("@discordbot:elsewhere")))
    }

    @Test
    fun `a profile doesn't list spaces that only hold another's chats`() {
        val tree = SpaceTree.build(listOf(top("mine", "a", "x"), top("theirs", "x"), top("empty"), top("unjoined", "z")), emptySet(), emptyMap())
        val known = listOf("a", "x").associateWith { room(it) }
        assertEquals(listOf("mine", "empty", "unjoined"), SpaceTree.visible(tree, known) { it.roomId == "a" }.map { it.id })
    }

    @Test
    fun `a linked person is in a space if any of their chats is`() {
        val space = Space("s", "s", null, setOf("whatsapp"), listOf(Space("t", "t", null, setOf("deep"))))
        val person = item(room("signal"), room("whatsapp"))
        val items = listOf(person, item(room("other")), item(room("deep")))
        assertEquals(listOf("signal", "deep"), SpaceTree.filter(items, space).map { it.key })
        assertEquals(items, SpaceTree.filter(items, null))
    }

    @Test
    fun `a change shows before sync brings it back`() {
        val tree = SpaceTree.build(listOf(top("s", "a", "b", "t"), sub("t", "c")), emptySet(), emptyMap())
        val edited = SpaceTree.withEdits(tree, mapOf(SpaceEdit("s", "a") to false, SpaceEdit("s", "new") to true, SpaceEdit("t", "deep") to true))
        assertEquals(setOf("b", "new"), edited[0].roomIds)
        assertEquals(setOf("c", "deep"), edited[0].subspaces[0].roomIds)
        assertTrue(SpaceTree.holds(edited[0], item(room("new"))))
        assertFalse(SpaceTree.holds(edited[0], item(room("deep"))))
    }

    @Test
    fun `muted chats only count as unread when they mention you`() {
        val space = Space("s", "s", null, setOf("a", "b", "c", "d"))
        val items = listOf(
            item(room("a", unread = 4)),
            item(room("b", unread = 1, muted = true)),
            item(room("c", unread = 1, mentions = 1, muted = true)),
            item(room("d")),
            item(room("elsewhere", unread = 1)),
        )
        assertEquals(2, SpaceTree.unread(items, space))
    }

    @Test
    fun `the server of an id keeps its port`() {
        assertEquals("example.org:8448", Spaces.serverName("@me:example.org:8448"))
    }
}
