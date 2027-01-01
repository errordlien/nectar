package app.nectar.core.matrix.honeycomb

import app.nectar.core.matrix.contacts.BridgeLookup
import app.nectar.core.matrix.contacts.BridgeLookup.Lookup
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.PortalLink
import app.nectar.core.matrix.profiles.AccountSpace
import app.nectar.core.matrix.profiles.BridgeSpaces
import app.nectar.core.matrix.profiles.JoinedSpace
import app.nectar.core.matrix.rooms.RoomSummary
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SMS = "@gmessagesbot:example.org"

private fun chat(id: String, name: String = id, at: Long = 0) = RoomSummary(
    roomId = id, name = name, avatarUrl = null, isDirect = true, isInvite = false, isFavourite = false,
    heroIds = emptyList(), lastMessage = null, lastMessageSender = null, lastMessageTimestampMillis = at,
    unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false,
)

private fun link(login: String?, bot: String = SMS) = PortalLink(bot, login, "Google Messages")

class LeftoverChatsTest {
    private val left = mutableListOf<String>()
    private var chats = listOf(chat("!new", "+61 400 000 001"), chat("!old", "0400 000 001", at = 1), chat("!gone", "Alex", at = 2), chat("!matrix"))
    private var links: Map<String, Lookup<List<PortalLink>>> = mapOf("!old" to Lookup.Found(listOf(link("old"))), "!gone" to Lookup.Found(listOf(link("old"))))
    private var whoami: (String) -> String = { account("\"space_room\":\"!space\"") }
    private var inSpace: Lookup<Set<String>> = Lookup.Found(setOf("!new"))

    private fun account(extra: String) = """{"bridge_bot":"$SMS","logins":[{"id":"new","name":"Phone",$extra}]}"""

    private fun <T> with(block: suspend (LeftoverChats) -> T): T = runBlocking {
        block(
            LeftoverChats(
                ownServer = "example.org",
                bridges = { listOf(HoneycombBridge("gmessages", "gmessages", "Google Messages", null)) },
                whoami = { BridgeWhoami.parse(JSONObject(whoami(it))) },
                links = { links[it] ?: Lookup.Found(emptyList()) },
                spaces = BridgeSpaces(
                    joinedSpaces = { listOf(JoinedSpace("!space", "Google Messages (Phone)"), JoinedSpace("!oldspace", "Google Messages (Phone)")) },
                    accountSpace = { Lookup.Found(AccountSpace(SMS, if (it == "!space") "new" else "old", Network.GoogleMessages, "Google Messages")) },
                    children = { if (it == "!space") inSpace else Lookup.Found(setOf("!old", "!gone")) },
                ),
                joinedChats = { chats },
                leave = { if (it == "!stuck") throw IOException("no") else left += it },
                scope = this,
            ),
        )
    }

    @Test
    fun `finds what the old account left, newest first`() {
        val account = with { it.find() }.accounts.single()
        assertEquals(listOf("!gone" to false, "!old" to true), account.chats.map { it.room.roomId to it.hasCurrent })
        assertEquals("old", account.loginId)
        assertEquals(listOf("!oldspace"), account.spaceIds)
        assertNull(account.doubt)
    }

    @Test
    fun `never lists a chat that's in use`() {
        // In the current account's space, though it still names an old id.
        inSpace = Lookup.Found(setOf("!new", "!old"))
        // Not in the space yet, and an earlier bridge's claim is still there.
        links = links + ("!old" to Lookup.Found(listOf(link("old")))) + ("!gone" to Lookup.Found(listOf(link("old"), link("new"))))
        assertEquals(emptyList<LeftoverAccount>(), with { it.find() }.accounts)
    }

    @Test
    fun `an account that only needs signing in again isn't gone`() {
        whoami = { """{"bridge_bot":"$SMS","logins":[{"id":"old","name":"Phone","state_event":"BAD_CREDENTIALS","space_room":"!space"}]}""" }
        assertEquals(emptyList<LeftoverAccount>(), with { it.find() }.accounts)
    }

    @Test
    fun `leaves out what a silent bridge may still use, and other servers' rooms`() {
        links = mapOf("!old" to Lookup.Found(listOf(link("x", "@otherbot:example.org"))), "!gone" to Lookup.Found(listOf(link("x", "@ircbot:elsewhere.org"))))
        assertEquals(LeftoverAccount.Doubt.UnknownBridge, with { it.find() }.accounts.single().also { assertEquals("!old", it.chats.single().room.roomId) }.doubt)
        whoami = { throw IOException("down") }
        val found = with { it.find() }
        assertEquals(emptyList<LeftoverAccount>(), found.accounts)
        assertEquals(listOf("Google Messages"), found.unreachable)
    }

    @Test
    fun `says when it can't be sure`() {
        whoami = { account("\"profile\":{}") }
        assertEquals(LeftoverAccount.Doubt.UnknownAccount, with { it.find() }.accounts.single().doubt)
        inSpace = Lookup.Failed
        whoami = { account("\"space_room\":\"!space\"") }
        assertTrue(runCatching { with { it.find() } }.exceptionOrNull() is IOException)
    }

    @Test
    fun `counts chats it couldn't check`() {
        links = links + ("!gone" to Lookup.Failed)
        val found = with { it.find() }
        assertEquals(1, found.unchecked)
        assertEquals(listOf("!old"), found.accounts.single().chats.map { it.room.roomId })
    }

    @Test
    fun `removes only what's picked, and the space with the last of it`() {
        with { l -> l.find().accounts.single().let { l.remove(it, it.chats.take(1)) } }
        assertEquals(listOf("!gone"), left)
        left.clear()
        assertEquals(0, with { l -> l.find().accounts.single().let { l.remove(it, it.chats) } }.size)
        assertEquals(listOf("!gone", "!old", "!oldspace"), left)
        left.clear()
        chats = chats + chat("!stuck")
        links = links + ("!stuck" to Lookup.Found(listOf(link("old"))))
        assertEquals(listOf("!stuck"), with { l -> l.find().accounts.single().let { l.remove(it, it.chats) } }.map { it.room.roomId })
        assertEquals(listOf("!gone", "!old"), left)
    }

    @Test
    fun `reads every bridge's claim on a room`() {
        fun event(type: String, content: String) = JSONObject("""{"type":"$type","sender":"@sender:example.org","content":$content}""")
        val full = """{"bridgebot":"$SMS","protocol":{"id":"gmessages","displayname":"Google Messages"},"channel":{"id":"1.5","fi.mau.receiver":"old"}}"""
        val state = JSONArray(
            listOf(
                event("m.bridge", full), event("uk.half-shot.bridge", full), event("m.bridge", "{}"), event("m.room.name", """{"name":"x"}"""),
                event("m.bridge", """{"protocol":{"id":"sms"},"channel":{"id":"5"}}"""),
            ),
        )
        assertEquals(listOf(link("old"), PortalLink("@sender:example.org", null, "sms")), BridgeLookup.parsePortalLinks(state))
    }
}
