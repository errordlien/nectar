package app.nectar.core.matrix.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushGatewayTest {

    @Test
    fun `discovery replaces path and query`() {
        assertEquals(
            "https://ntfy.example.org/_matrix/push/v1/notify",
            PushGateway.discoveryUrl("https://ntfy.example.org/upAbC123?up=1"),
        )
    }

    @Test
    fun `discovery keeps the port`() {
        assertEquals(
            "http://192.168.1.10:8080/_matrix/push/v1/notify",
            PushGateway.discoveryUrl("http://192.168.1.10:8080/up/xyz"),
        )
    }

    @Test
    fun `non http endpoints have no discovery url`() {
        assertNull(PushGateway.discoveryUrl("content://whatever"))
        assertNull(PushGateway.discoveryUrl("not a url"))
    }

    @Test
    fun `recognises a matrix gateway response`() {
        assertTrue(PushGateway.isMatrixGateway("""{"unifiedpush":{"gateway":"matrix"}}"""))
        assertTrue(PushGateway.isMatrixGateway("""{"gateway":"matrix","unifiedpush":{"gateway":"matrix"}}"""))
        assertFalse(PushGateway.isMatrixGateway("""{"unifiedpush":{"version":1}}"""))
        assertFalse(PushGateway.isMatrixGateway("<html>404</html>"))
        assertFalse(PushGateway.isMatrixGateway(null))
    }

    @Test
    fun `fcm gateway defaults to the homeserver origin`() {
        assertEquals(
            "https://matrix.example.org/_matrix/push/v1/notify",
            PushGateway.forHomeserver("https://matrix.example.org/"),
        )
        assertEquals(
            "https://hs.example:8448/_matrix/push/v1/notify",
            PushGateway.forHomeserver("https://hs.example:8448/some/path"),
        )
        assertNull(PushGateway.forHomeserver("nonsense"))
    }

    @Test
    fun `validates gateway urls`() {
        assertTrue(PushGateway.isValidUrl("https://push.example.org/_matrix/push/v1/notify"))
        assertTrue(PushGateway.isValidUrl("http://192.168.1.5:5000/_matrix/push/v1/notify"))
        assertFalse(PushGateway.isValidUrl("push.example.org"))
        assertFalse(PushGateway.isValidUrl("ftp://push.example.org"))
        assertFalse(PushGateway.isValidUrl(""))
    }

    @Test
    fun `empty 502 from sygnal points at google refusing the push`() {
        val text = PushGateway.explainFailure(502, "", "TwistedWeb/24.11.0", google = true, firebaseProject = "nectar-bd9c2")
        assertTrue(text.startsWith("Sygnal answered 502"))
        assertTrue(text.contains("401 from server"))
        assertTrue(text.contains("nectar-bd9c2"))
        assertFalse(text.contains("reverse proxy couldn't reach"))
    }

    @Test
    fun `empty 502 with no server header hedges towards the proxy`() {
        val text = PushGateway.explainFailure(502, "", null, google = true)
        assertTrue(text.startsWith("Most likely Sygnal"))
        assertTrue(text.contains("reverse proxy couldn't reach Sygnal"))
    }

    @Test
    fun `html 502 from a proxy says the proxy can't reach sygnal`() {
        val body = "<html><head><title>502 Bad Gateway</title></head><body><center><h1>502 Bad Gateway</h1></center><hr><center>nginx</center></body></html>"
        val text = PushGateway.explainFailure(502, body, "nginx", google = true)
        assertTrue(text.startsWith("Your reverse proxy (nginx) couldn't reach"))
        assertTrue(text.contains("5000"))
        assertTrue(text.contains("502 Bad Gateway"))
        assertFalse(text.contains("<"))
    }

    @Test
    fun `404 means the path isn't routed to the gateway`() {
        val text = PushGateway.explainFailure(404, "{\"errcode\":\"M_UNRECOGNIZED\"}", "Synapse", google = true)
        assertTrue(text.contains("/_matrix/push/"))
    }

    @Test
    fun `other answers keep a short summary of the body`() {
        val text = PushGateway.explainFailure(418, "x".repeat(400), null, google = false)
        assertTrue(text.startsWith("The gateway answered 418."))
        assertTrue(text.length < 220)
    }
}
