package app.nectar.core.matrix.timeline

import app.nectar.core.matrix.contacts.Network
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MergedRoutingTest {
    private fun msg(key: String, ts: Long, room: String?, own: Boolean = false) = TimelineEntry.Message(
        key = key, id = EventRef.Remote("\$$key"), senderId = if (own) "@me:hs" else "@them:hs", senderName = null,
        senderAvatarUrl = null, isOwn = own, timestampMillis = ts, body = MessageBody.Text(key), isEdited = false,
        reactions = emptyList(), sendState = SendState.Sent, roomId = room,
    )

    private val rooms = listOf(ChatRoom("!wa", Network.WhatsApp), ChatRoom("!sig", Network.Signal), ChatRoom("!mx", null))

    @Test fun `a plain chat has no network choice`() {
        assertEquals(emptyList<SendRoute>(), MergedRouting.options(rooms.take(1)))
        assertNull(MergedRouting.route(rooms.take(1), "!wa", emptyList()))
    }

    @Test fun `follows where they last wrote until you pick`() {
        val shown = listOf(msg("a", 1, "!wa"), msg("b", 2, "!sig"), msg("c", 3, "!wa", own = true))
        assertEquals(SendRoute("!sig", Network.Signal, automatic = true), MergedRouting.route(rooms, null, shown))
        assertEquals(SendRoute("!mx", Network.Matrix, automatic = false), MergedRouting.route(rooms, "!mx", shown))
        // A pick for a room that's since been unlinked is forgotten.
        assertEquals(SendRoute("!sig", Network.Signal, automatic = true), MergedRouting.route(rooms, "!gone", shown))
        assertEquals("!wa", MergedRouting.route(rooms, null, emptyList())?.roomId)
    }

    @Test fun `actions go to the room the message is in`() {
        val older = mapOf<EventRef, String>(EventRef.Remote("\$old") to "!sig")
        val shown = listOf(msg("a", 1, "!mx"))
        assertEquals("!mx", MergedRouting.roomOf(EventRef.Remote("\$a"), shown, older))
        assertEquals("!sig", MergedRouting.roomOf(EventRef.Remote("\$old"), shown, older))
        assertNull(MergedRouting.roomOf(EventRef.Remote("\$unknown"), shown, older))
        assertEquals("!sig", MergedRouting.pick(rooms, "!sig") { it.roomId }?.roomId)
        assertEquals("!wa", MergedRouting.pick(rooms, null) { it.roomId }?.roomId)
    }
}
