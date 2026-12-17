package app.nectar.core.matrix.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerPusherTest {

    @Test
    fun `parses the pushers response`() {
        val body = """
            {"pushers":[{"pushkey":"https://ntfy.example/upAbc?up=1","kind":"http","app_id":"app.nectar.android",
              "app_display_name":"Nectar","device_display_name":"Nectar on Google Pixel 9","lang":"en-AU",
              "data":{"url":"https://ntfy.example/_matrix/push/v1/notify","format":"event_id_only"}},
             {"pushkey":"abc","kind":"email","app_id":"m.email","data":{}}]}
        """.trimIndent()
        val pushers = ServerPusher.parseList(body)
        assertEquals(2, pushers.size)
        val nectar = pushers[0]
        assertEquals("https://ntfy.example/upAbc?up=1", nectar.pushkey)
        assertEquals("app.nectar.android", nectar.appId)
        assertEquals("https://ntfy.example/_matrix/push/v1/notify", nectar.gatewayUrl)
        assertEquals("event_id_only", nectar.format)
        assertNull(pushers[1].gatewayUrl)
    }

    @Test
    fun `no pushers`() {
        assertTrue(ServerPusher.parseList("{}").isEmpty())
        assertTrue(ServerPusher.parseList("""{"pushers":[]}""").isEmpty())
    }
}
