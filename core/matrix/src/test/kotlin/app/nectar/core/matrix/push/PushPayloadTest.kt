package app.nectar.core.matrix.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushPayloadTest {

    @Test
    fun `parses the push gateway envelope`() {
        val body = """
            {"notification":{"event_id":"${'$'}ev:hs","room_id":"!room:hs","prio":"high",
             "counts":{"unread":3},"devices":[{"app_id":"app.nectar.android","pushkey":"https://ntfy/up1"}]}}
        """.trimIndent()
        val payload = PushPayload.parse(body)!!
        assertEquals("!room:hs", payload.roomId)
        assertEquals("\$ev:hs", payload.eventId)
        assertEquals(3, payload.unread)
        assertFalse(payload.isBadgeOnly)
    }

    @Test
    fun `parses a bare notification object`() {
        val payload = PushPayload.parse("""{"event_id":"${'$'}e","room_id":"!r"}""")!!
        assertEquals("!r", payload.roomId)
        assertNull(payload.unread)
    }

    @Test
    fun `badge update has counts but no event`() {
        val payload = PushPayload.parse("""{"notification":{"counts":{"unread":0}}}""")!!
        assertTrue(payload.isBadgeOnly)
        assertEquals(0, payload.unread)
    }

    @Test
    fun `junk is ignored`() {
        assertNull(PushPayload.parse("not json"))
        assertNull(PushPayload.parse("{}"))
        assertNull(PushPayload.parse("""{"notification":{}}"""))
    }
}
