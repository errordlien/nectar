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
}
