package app.nectar.core.matrix.profiles

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.BridgeLookup.Lookup
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.honeycomb.BridgeWhoami
import app.nectar.core.matrix.rooms.RoomSummary
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ME = "@me:example.org"

internal fun room(id: String, vararg heroes: String) = RoomSummary(
    roomId = id, name = id, avatarUrl = null, isDirect = true, isInvite = false, isFavourite = false,
    heroIds = heroes.toList(), lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = null,
    unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false,
)

class ChatSourcesTest {
    private val first = BridgedAccount("bot|1", Network.WhatsApp, "WhatsApp", "+61 1", setOf("!a", "!both"))
    private val second = BridgedAccount("bot|2", Network.WhatsApp, "WhatsApp", "+61 2", setOf("!b", "!both"))
    private val sources = ChatSources(listOf(first, second))

    @Test
    fun `chats belong to the account whose space has them`() {
        assertEquals(listOf("bot|1"), sources.of(room("!a"), ME))
        assertEquals(listOf("bot|1", "bot|2"), sources.of(room("!both"), ME))
        assertEquals(listOf(ChatSources.MATRIX), sources.of(room("!m", "@friend:elsewhere.org"), ME))
    }

    @Test
    fun `a new chat could be any account's until the bridge says`() {
        assertEquals(listOf("bot|1", "bot|2"), sources.of(room("!new", "@whatsapp_614:example.org"), ME))
        assertEquals(listOf("network:Signal"), sources.of(room("!s", "@signal_x:example.org"), ME))
    }

    @Test
    fun `lists what a profile can show`() {
        val list = sources.list(listOf(room("!a"), room("!s", "@signal_x:example.org"), room("!w", "@whatsapp_614:example.org")), ME)
        assertEquals(listOf(ChatSources.MATRIX, "network:Signal", "bot|1", "bot|2"), list.map { it.key })
    }

    @Test
    fun `survives being stored`() = assertEquals(sources, ChatSources.decode(sources.encode()))

    @Test
    fun `a profile shows only its own number`() {
        val set = ProfileSet().add(Profile("w", "Work")).showOnlyIn("bot|1", setOf("main")).showOnlyIn("bot|2", setOf("w"))
        val home = ProfileView(set, set.find("main")!!, sources, ME)
        assertTrue(home.shows(room("!a")) && home.shows(room("!both")) && home.shows(room("!m")))
        assertFalse(home.shows(room("!b")))
        assertEquals(listOf("w"), home.profilesFor(room("!b")).map { it.id })
    }

    @Test
    fun `nothing slips through before the accounts are known`() {
        val set = ProfileSet().add(Profile("w", "Work")).showOnlyIn("bot|1", setOf("main"))
        val work = ProfileView(set, set.find("w")!!, sources = null, ownUserId = ME)
        assertFalse(work.ready)
        assertFalse(work.shows(room("!a")))
        assertTrue(ProfileView(set, set.find("main")!!, null, ME).shows(room("!a")))
    }

    @Test
    fun `follows spaces inside an account's space`() = runBlocking {
        val spaces = BridgeSpaces(
            joinedSpaces = { listOf(JoinedSpace("!s", "WhatsApp (+61 1)"), JoinedSpace("!community", "Club"), JoinedSpace("!own", "Mine")) },
            accountSpace = { if (it == "!s") Lookup.Found(AccountSpace("bot", "1", Network.WhatsApp, "WhatsApp")) else Lookup.None },
            children = { if (it == "!s") Lookup.Found(setOf("!a", "!community")) else Lookup.Found(setOf("!c", "!s")) },
        )
        assertEquals(listOf(BridgedAccount("bot|1", Network.WhatsApp, "WhatsApp", "+61 1", setOf("!a", "!c"))), spaces.find()?.accounts)
    }

    @Test
    fun `a server that doesn't answer changes nothing`() = runBlocking {
        assertNull(BridgeSpaces({ listOf(JoinedSpace("!s", "")) }, { Lookup.Failed }, { Lookup.None }).find())
    }

    @Test
    fun `reads the space a bridge makes`() {
        val info = """{"bridgebot":"@whatsappbot:example.org","protocol":{"id":"whatsapp","displayname":"WhatsApp"},
            "channel":{"id":"__personal_filtering_space__","fi.mau.receiver":"61400000000"},"com.beeper.room_type.v2":"personal_filtering_space"}"""
        assertEquals(
            AccountSpace("@whatsappbot:example.org", "61400000000", Network.WhatsApp, "WhatsApp"),
            BridgeLookup.parseAccountSpace(JSONObject(info)),
        )
        assertNull(BridgeLookup.parseAccountSpace(JSONObject("""{"bridgebot":"@b:x","channel":{"id":"123"}}""")))
        val state = """[{"type":"m.space.child","state_key":"!a","content":{"via":["x"]}},
            {"type":"m.space.child","state_key":"!gone","content":{}},{"type":"m.room.name","state_key":"","content":{"name":"n"}}]"""
        assertEquals(setOf("!a"), BridgeLookup.parseSpaceChildren(JSONArray(state)))
    }

    @Test
    fun `Honeycomb's accounts have the same keys`() {
        val whoami = BridgeWhoami.parse(JSONObject("""{"bridge_bot":"@whatsappbot:example.org","logins":[{"id":"61400000000"}]}"""))
        assertEquals("@whatsappbot:example.org|61400000000", whoami.accounts.single().sourceKey)
    }
}
