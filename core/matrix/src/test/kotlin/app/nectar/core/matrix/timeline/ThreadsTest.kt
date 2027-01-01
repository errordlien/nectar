package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ThreadsTest {

    private fun message(key: String, root: String? = null, room: String? = null, state: SendState = SendState.Sent, replies: Int = 0) = TimelineEntry.Message(
        key = key, id = EventRef.Remote(key), senderId = "@a:hs", senderName = null, senderAvatarUrl = null,
        isOwn = false, timestampMillis = 0, body = MessageBody.Text(key), isEdited = false, reactions = emptyList(),
        sendState = state, threadRoot = root, threadReplies = replies, roomId = room,
    )

    private fun rows(vararg entries: TimelineEntry) = Threads.fold(entries.toList()).map { e ->
        if (e is TimelineEntry.ThreadActivity) "${e.rootEventId}:${e.replies.joinToString("") { it.key }}" else e.key
    }

    @Test
    fun `replies that follow each other in a thread become one row`() {
        assertEquals(
            listOf("r", "r:ab", "m", "r:c"),
            rows(message("r", replies = 3), message("a", "r"), message("b", "r"), message("m"), message("c", "r")),
        )
    }

    @Test
    fun `different threads, days and networks stay apart`() {
        assertEquals(
            listOf("r:a", "s:b", "day", "s:c"),
            rows(message("a", "r"), message("b", "s"), TimelineEntry.DayDivider("day", 0), message("c", "s")),
        )
        assertEquals(listOf("r:a", "r:b"), rows(message("a", "r", room = "!1"), message("b", "r", room = "!2")))
    }

    @Test
    fun `a reply that didn't send stays on its own, to be retried`() {
        assertEquals(listOf("r:a", "b"), rows(message("a", "r"), message("b", "r", state = SendState.Failed)))
    }

    @Test
    fun `a row keeps its key and says when it grew`() {
        val one = Threads.fold(listOf(message("a", "r"))).single()
        val two = Threads.fold(listOf(message("a", "r"), message("b", "r"))).single()
        assertEquals(one.key, two.key)
        assertEquals("a" to "b", one.latestKey to two.latestKey)
    }

    @Test
    fun `a chat without threads is left as it is`() {
        val entries = listOf(message("a"), message("b"))
        assertSame(entries, Threads.fold(entries))
    }

    @Test
    fun `a message opens the thread it's in, or else starts one`() {
        assertEquals("r", message("a", "r").threadToOpen)
        assertEquals("a", message("a").threadToOpen)
        assertEquals(null, message("a").copy(id = EventRef.Local("t")).threadToOpen)
    }
}
