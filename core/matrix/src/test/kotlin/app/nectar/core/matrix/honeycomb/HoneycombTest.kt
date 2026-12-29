package app.nectar.core.matrix.honeycomb

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoneycombTest {

    private class Fake(val routes: Map<String, Pair<Int, String>>) : HoneycombTransport {
        val calls = mutableListOf<String>()
        override fun request(method: String, url: String, token: String?, body: String?, timeoutMs: Int): Pair<Int, String> {
            calls += "$method $url ${token ?: "-"} ${body ?: ""}".trim()
            return routes["$method $url"] ?: (404 to """{"errcode":"M_UNRECOGNIZED","error":"Unrecognized request"}""")
        }
    }

    private fun hc(fake: Fake) = Honeycomb({ "https://matrix.example.com/" }, "example.com", { "tok" }, fake)

    @Test fun findsHoneycombOnTheHomeserver() = runBlocking {
        val fake = Fake(
            mapOf(
                "GET https://matrix.example.com/_honeycomb/client/v1/info" to (200 to """{"name":"honeycomb","version":"v0.0.1"}"""),
                "GET https://matrix.example.com/_honeycomb/client/v1/bridges" to
                    (200 to """{"userId":"@a:example.com","bridges":[{"id":"whatsapp","type":"whatsapp","title":"WhatsApp","loginHint":"Scan"}]}"""),
            ),
        )
        val h = hc(fake)
        assertEquals("https://matrix.example.com/_honeycomb/client/v1", h.discover())
        assertEquals(listOf(HoneycombBridge("whatsapp", "whatsapp", "WhatsApp", "Scan")), h.bridges())
        assertTrue(fake.calls.last().contains(" tok"))
    }

    @Test fun followsTheWellKnown() = runBlocking {
        val fake = Fake(
            mapOf(
                "GET https://example.com/.well-known/matrix/client" to
                    (200 to """{"m.homeserver":{"base_url":"https://matrix.example.com"},"net.hive.honeycomb":{"api":"https://hc.example.com/_honeycomb/client/v1/"}}"""),
                "GET https://hc.example.com/_honeycomb/client/v1/info" to (200 to """{"name":"honeycomb"}"""),
            ),
        )
        assertEquals("https://hc.example.com/_honeycomb/client/v1", hc(fake).discover())
    }

    @Test fun ignoresAWellKnownWithoutHttps() = runBlocking {
        for (api in listOf("http://hc.example.com/api", "hc.example.com/api", "https:/api", "ftp://hc.example.com/api")) {
            val fake = Fake(
                mapOf(
                    "GET https://example.com/.well-known/matrix/client" to (200 to """{"net.hive.honeycomb":{"api":"$api"}}"""),
                    "GET $api/info" to (200 to """{"name":"honeycomb"}"""),
                ),
            )
            assertNull(api, hc(fake).discover())
            assertTrue(api, fake.calls.none { it.startsWith("GET $api") })
        }
    }

    @Test fun noHoneycomb() = runBlocking {
        assertNull(hc(Fake(emptyMap())).discover())
    }

    @Test fun stepsAndErrors() = runBlocking {
        val base = "https://matrix.example.com/_honeycomb/client/v1"
        val fake = Fake(
            mapOf(
                "GET $base/info" to (200 to """{"name":"honeycomb"}"""),
                "POST $base/bridges/meta/provision/v3/login/start/cookies" to
                    (200 to """{"login_id":"L 1","step_id":"s1","type":"cookies","cookies":{"url":"https://m.com","fields":[]}}"""),
                "POST $base/bridges/meta/provision/v3/login/step/L%201/s1/cookies" to (400 to """{"errcode":"FI.MAU.META_BAD","error":"Those cookies didn't work"}"""),
            ),
        )
        val h = hc(fake)
        val step = h.startLogin("meta", "cookies")
        assertEquals("L 1", step.loginId)
        val e = runCatching { h.submit("meta", step, mapOf("xs" to "1")) }.exceptionOrNull() as HoneycombException
        assertEquals("Those cookies didn't work", e.message)
        assertEquals(400, e.status)
        assertTrue(fake.calls.last().endsWith("""{"xs":"1"}"""))
    }
}
