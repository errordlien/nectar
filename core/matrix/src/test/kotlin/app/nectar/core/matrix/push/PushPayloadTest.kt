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

    @Test
    fun `parses an fcm data message from sygnal`() {
        val data = mapOf(
            "event_id" to "\$ev:hs",
            "room_id" to "!room:hs",
            "prio" to "high",
            "unread" to "2",
            "missed_calls" to "0",
        )
        val payload = PushPayload.fromData(data)!!
        assertEquals("!room:hs", payload.roomId)
        assertEquals("\$ev:hs", payload.eventId)
        assertEquals(2, payload.unread)
        assertFalse(payload.isBadgeOnly)
    }

    @Test
    fun `fcm badge update has only a count`() {
        val payload = PushPayload.fromData(mapOf("unread" to "0", "prio" to "high"))!!
        assertTrue(payload.isBadgeOnly)
        assertEquals(0, payload.unread)
    }

    @Test
    fun `fcm message without matrix fields is ignored`() {
        assertNull(PushPayload.fromData(mapOf("prio" to "high")))
        assertNull(PushPayload.fromData(emptyMap()))
    }

    @Test
    fun `says which account a push is for`() {
        val body = """
            {"notification":{"event_id":"${'$'}e","room_id":"!r","devices":[{"app_id":"app.nectar.android","pushkey":"k",
             "data":{"format":"event_id_only","default_payload":{"nectar_account":"m1abc"}}}]}}
        """.trimIndent()
        assertEquals("m1abc", PushPayload.parse(body)!!.slotId)
        assertEquals("m1abc", PushPayload.fromData(mapOf("event_id" to "\$e", "room_id" to "!r", "nectar_account" to "m1abc"))!!.slotId)
        assertNull(PushPayload.fromData(mapOf("event_id" to "\$e", "room_id" to "!r"))!!.slotId)
    }

    @Test
    fun `another device asks to be verified`() {
        val body = """{"notification":{"prio":"high","devices":[{"app_id":"a","pushkey":"k",
            "data":{"default_payload":{"nectar_account":"m1abc","nectar_wake":"verify"}}}]}}"""
        for (payload in listOf(PushPayload.parse(body)!!, PushPayload.fromData(mapOf("nectar_account" to "m1abc", "nectar_wake" to "verify", "prio" to "high"))!!)) {
            assertTrue(payload.wakesToVerify)
            assertEquals("m1abc", payload.slotId)
        }
        assertFalse(PushPayload.fromData(mapOf("unread" to "1"))!!.wakesToVerify)
        assertNull(PushPayload.fromData(mapOf("nectar_wake" to "something else")))
    }
}
