package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.ContactsState
import app.nectar.core.matrix.contacts.Identity
import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.contacts.Person
import app.nectar.core.matrix.rooms.RoomFilter
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val last = String(Character.toChars(0x3134A))

    @Test
    fun everyWordBecomesARequiredPrefix() {
        assertEquals("+body:[din TO din$last} +body:[sat TO sat$last}", SearchQuery.prefixQuery(" Din, SAT!"))
        assertEquals("+\"don\" +\"t\"", SearchQuery.wholeWordQuery("don't"))
    }

    @Test
    fun queryOperatorsAreJustPunctuation() {
        assertEquals("+\"body\" +\"a\" +\"or\" +\"b\"", SearchQuery.wholeWordQuery("body:(a) OR -b*\"["))
    }

    @Test
    fun longWordsAreCutToWhatTheIndexKeeps() {
        assertEquals("+\"${"a".repeat(30)}\"", SearchQuery.wholeWordQuery("a".repeat(100)))
        // Three bytes each, never cut inside a character.
        assertEquals("+\"${"京".repeat(10)}\"", SearchQuery.wholeWordQuery("京".repeat(50)))
    }

    @Test
    fun singleLettersAndPunctuationAreNotSearched() {
        assertFalse(SearchQuery.isSearchable("a"))
        assertFalse(SearchQuery.isSearchable("?! …"))
        assertTrue(SearchQuery.isSearchable("ok"))
    }

    @Test
    fun highlightsWordStartsOnly() {
        assertEquals(listOf(0..2, 10..12), SearchQuery.highlights("Dinner on Saturday, not undin", "din sat"))
        assertEquals(emptyList<IntRange>(), SearchQuery.highlights("hello", "help"))
    }

    @Test
    fun snippetShowsTheMatchInALongMessage() {
        val text = "word ".repeat(100) + "the needle\nis here " + "tail ".repeat(100)
        val snippet = SearchQuery.snippet(text, "needle")
        assertTrue(snippet, "needle is here" in snippet)
        assertTrue(snippet.startsWith("…") && snippet.endsWith("…"))
        assertTrue(snippet.length <= 162)
        assertEquals("short one", SearchQuery.snippet("short\n one", "one"))
        // No space to break at before the match.
        assertTrue("needle" in SearchQuery.snippet("-".repeat(80) + "needle", "needle"))
    }

    private fun person(name: String, room: String, vararg identities: Identity) =
        Person("@$name:x.org", name, null, identities.map { it.copy(roomIds = listOf(room)) })

    private fun identity(id: String, name: String?, vararg identifiers: String) =
        Identity("@$id:x.org", Network.WhatsApp, name, null, identifiers.toSet())

    @Test
    fun findsPeopleByNameNumberEmailAndId() {
        val p = person(
            "Zoë Lee", "!1",
            identity("whatsapp_61412345678", "Zoë Lee", "tel:+61412345678"),
            identity("signal_ab", "Zo from work", "mailto:zoe@example.org"),
        )
        listOf("zoe", "lee zoë", "work", "0412 345", "+61 412", "zoe@exam", "signal_ab").forEach {
            assertTrue(it, ContactSearch.matches(p, it))
        }
        listOf("lee sam", "0499", "12", "x.org").forEach { assertFalse(it, ContactSearch.matches(p, it)) }
    }

    @Test
    fun othersLeavesOutChatsAlreadyShown() {
        val a = person("Sam B", "!a", identity("a", "Sam B"))
        val b = person("Sam A", "!b", identity("b", "Sam A"))
        val state = ContactsState(people = listOf(a, b))
        assertEquals(listOf(b, a), ContactSearch.others(state, "sam", emptySet()))
        assertEquals(listOf(b), ContactSearch.others(state, "sam", setOf("!a")))
        assertEquals(emptyList<Person>(), ContactSearch.others(state, " ", emptySet()))
    }

    private fun hit(id: String, at: Long, text: String = id) = MessageHit(
        RoomSummary("!r", "Room", null, false, false, false, emptyList(), lastMessage = null, lastMessageSender = null,
            lastMessageTimestampMillis = null, unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false),
        id, "@s:x.org", null, false, at, text,
    )

    @Test
    fun mergesBothSourcesNewestFirst() {
        val merged = MessageHit.merge(listOf(hit("a", 5, "local"), hit("b", 1)), listOf(hit("c", 9), hit("a", 5, "server")))
        assertEquals(listOf("c", "a", "b"), merged.map { it.eventId })
        assertEquals("local", merged[1].text)
    }

    @Test
    fun readsServerResults() {
        val page = ServerSearch.parse(
            JSONObject(
                """{"search_categories":{"room_events":{"count":3,"next_batch":"n1","results":[
                {"rank":1,"result":{"type":"m.room.message","room_id":"!r:x","event_id":"${'$'}1","sender":"@a:x","origin_server_ts":7,
                  "content":{"msgtype":"m.text","body":"hello"}},"context":{"profile_info":{"@a:x":{"displayname":"Ann"}}}},
                {"rank":1,"result":{"type":"m.room.message","room_id":"!r:x","event_id":"${'$'}2","sender":"@a:x","origin_server_ts":8,
                  "content":{"body":"* fixed","m.new_content":{"body":"fixed"},"m.relates_to":{"rel_type":"m.replace","event_id":"${'$'}0"}}},
                  "context":{"profile_info":{"@a:x":{"displayname":null}}}},
                {"rank":1,"result":{"type":"m.room.topic","room_id":"!r:x","event_id":"${'$'}3","sender":"@a:x","content":{"topic":"hello"}}}
                ]}}}""",
            ),
        )
        assertEquals("n1", page.nextBatch)
        assertEquals(
            listOf(
                ServerSearch.Hit("!r:x", "\$1", "@a:x", "Ann", 7, "hello"),
                ServerSearch.Hit("!r:x", "\$0", "@a:x", null, 8, "fixed"),
            ),
            page.hits,
        )
        assertNull(ServerSearch.parse(JSONObject("{}")).nextBatch)
    }

    private fun message(id: String, at: Long) = TimelineEntry.Message(
        id, EventRef.Remote(id), "@s:x.org", null, null, false, at, MessageBody.Text(id), false, emptyList(), SendState.Sent,
    )

    @Test
    fun targetFallsBackToTheClosestMessage() {
        val entries = listOf(TimelineEntry.DayDivider("d", 40), message("a", 10), message("b", 50), message("c", 90))
        assertEquals(3, MessageTarget("!r", "c", 0).indexIn(entries))
        assertEquals(2, MessageTarget("!r", "edit-of-b", 60).indexIn(entries))
        assertEquals(-1, MessageTarget("!r", "c", 0).indexIn(entries.take(1)))
    }

    @Test
    fun chatListFiltersApplyToMessages() {
        val h = hit("a", 1).let { it.copy(room = it.room.copy(heroIds = listOf("@signal_1:x.org", "@signal_2:x.org"))) }
        val none = ContactsState()
        assertTrue(h.fits(RoomFilter.All, null, none, "@me:x.org"))
        assertTrue(h.fits(RoomFilter.Groups, Network.Signal, none, "@me:x.org"))
        assertFalse(h.fits(RoomFilter.All, Network.WhatsApp, none, "@me:x.org"))
        assertFalse(h.fits(RoomFilter.People, null, none, "@me:x.org"))
    }
}
