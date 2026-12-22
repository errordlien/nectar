package app.nectar.core.matrix.search

import app.nectar.core.matrix.contacts.Network
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.rooms.RoomSummary
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.PollOption
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.core.matrix.util.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFindTest {

    private val chat = listOf(
        TimelineEntry.TimelineStart("start"),
        message("hello", 1, MessageBody.Text("Hello there")),
        message("photo", 2, attachment(AttachmentKind.Image, "IMG_1.jpg", caption = "Beach day"), sender = "Sam"),
        message("video", 3, attachment(AttachmentKind.Video, "clip.mp4")),
        message("links", 4, MessageBody.Text("See https://example.com/a and https://example.org.")),
        message("poll", 5, poll("Dinner?", "Pizza", "Sushi")),
        message("sticker", 6, attachment(AttachmentKind.Sticker, "wave.webp")),
        message("file", 7, attachment(AttachmentKind.File, "lease.pdf")),
        message("deleted", 8, MessageBody.Redacted),
        message("sending", 9, MessageBody.Text("https://unsent.example"), id = EventRef.Local("t1")),
    )

    private fun ids(section: ChatSection, query: String = "") = ChatFinds.inMessages(chat, section, query, ROOM).map { it.target.eventId }

    @Test
    fun `each section lists its own kind, newest first`() {
        assertEquals(listOf("file", "poll", "links", "video", "photo"), ids(ChatSection.All))
        assertEquals(listOf("photo"), ids(ChatSection.Images))
        assertEquals(listOf("video"), ids(ChatSection.Videos))
        assertEquals(listOf("poll"), ids(ChatSection.Polls))
        // Pinned gets the pinned messages, whatever they are.
        assertEquals(listOf("file", "sticker", "poll", "links", "video", "photo", "hello"), ids(ChatSection.Pinned))
    }

    @Test
    fun `a message with two links gives two results`() {
        val links = ChatFinds.inMessages(chat, ChatSection.Links, "", ROOM)
        assertEquals(listOf("https://example.com/a", "https://example.org"), links.map { it.link })
        assertEquals(2, links.map { it.key }.distinct().size)
        assertEquals(listOf("links", "links"), links.map { it.target.eventId })
    }

    @Test
    fun `typing searches within the section, and every message in All`() {
        assertEquals(listOf("hello"), ids(ChatSection.All, "hel"))
        assertEquals(listOf("photo"), ids(ChatSection.All, "beach"))
        assertEquals(emptyList<String>(), ids(ChatSection.Videos, "beach"))
        // By an answer, a file name, or who sent it.
        assertEquals(listOf("poll"), ids(ChatSection.Polls, "sushi"))
        assertEquals(listOf("video"), ids(ChatSection.Videos, "clip"))
        assertEquals(listOf("photo"), ids(ChatSection.Images, "sam"))
        assertEquals(emptyList<String>(), ids(ChatSection.All, "sam"))
        // One letter isn't a search yet.
        assertEquals(listOf("photo"), ids(ChatSection.Images, "x"))
    }

    @Test
    fun `merging keeps one copy, newest first, and fills in the sender`() {
        val loaded = ChatFinds.inMessages(chat, ChatSection.All, "hel", ROOM)
        val hits = listOf(hit("hello", 1, "Hello there"), hit("old", 0, "Help"), hit("new", 20, "Hello again"))
        val merged = ChatFinds.merge(loaded, hits, mapOf(ROOM to null))
        assertEquals(listOf("new", "hello", "old"), merged.map { it.target.eventId })
        assertEquals("Alex", merged.first().senderName)
        assertEquals(null, merged.first().network)
        val linked = ChatFinds.merge(emptyList(), hits.take(1), mapOf(ROOM to Network.WhatsApp, "!b" to Network.Signal))
        assertEquals(Network.WhatsApp, linked.single().network)
    }

    @Test
    fun `an edited message found by its edit isn't shown twice`() {
        val edited = listOf(message("original", 1, MessageBody.Text("Hello Sam")).copy(isEdited = true))
        val loaded = ChatFinds.inMessages(edited, ChatSection.All, "hello", ROOM)
        assertEquals(listOf("original"), ChatFinds.merge(loaded, listOf(hit("edit", 5, "Hello Sam")), mapOf(ROOM to null)).map { it.key })
    }

    @Test
    fun `links hidden in formatting count, mentions don't`() {
        assertEquals(
            listOf("https://a.example/x?b=1&c=2"),
            Links.shared("Sam: this one", """<a href="https://matrix.to/#/@sam:x">Sam</a>: <a class="l" href="https://a.example/x?b=1&amp;c=2">this one</a>"""),
        )
        assertEquals(listOf("https://a.example"), Links.shared("https://a.example", """<a href="https://a.example/">https://a.example</a>"""))
        assertEquals(emptyList<String>(), Links.shared("no links"))
    }

    @Test
    fun `every word has to start a word`() {
        assertTrue(SearchQuery.matches("Dinner on Saturday", "sat din"))
        assertFalse(SearchQuery.matches("Dinner on Saturday", "din sun"))
        assertFalse(SearchQuery.matches("Dinner", "inner"))
    }

    @Test
    fun `the server is asked for the chat's rooms only`() {
        fun filter(rooms: Set<String>?) = ServerSearch.request("hi", rooms)
            .getJSONObject("search_categories").getJSONObject("room_events").getJSONObject("filter")
        assertEquals(ROOM, filter(setOf(ROOM)).getJSONArray("rooms").getString(0))
        assertFalse(filter(null).has("rooms"))
    }

    private fun hit(eventId: String, at: Long, text: String) = MessageHit(room, eventId, "@alex:x", null, false, at, text)

    private fun message(name: String, at: Long, body: MessageBody, sender: String = "Alex", id: EventRef = EventRef.Remote(name)) =
        TimelineEntry.Message(
            key = name, id = id, senderId = "@${sender.lowercase()}:x", senderName = sender, senderAvatarUrl = null, isOwn = false,
            timestampMillis = at, body = body, isEdited = false, reactions = emptyList(), sendState = SendState.Sent,
        )

    private fun attachment(kind: AttachmentKind, filename: String, caption: String? = null) =
        MessageBody.Attachment(kind, filename, caption, MediaRef.fromMxcUrl("mxc://a/$filename"), null, null, null, null, null)

    private fun poll(question: String, vararg answers: String) =
        MessageBody.Poll(question, false, 1, answers.map { PollOption(it, it, 0, false) }, 0, false)

    private val room = RoomSummary(
        roomId = ROOM, name = "Alex", avatarUrl = null, isDirect = true, isInvite = false, isFavourite = false,
        heroIds = emptyList(), heroes = emptyList(), serviceMemberIds = emptyList(), lastMessage = null, lastMessageSender = null,
        lastMessageTimestampMillis = null, unreadMessages = 0, unreadMentions = 0, isMarkedUnread = false, joinedMembers = 2,
    )

    private companion object {
        const val ROOM = "!a:x"
    }
}
