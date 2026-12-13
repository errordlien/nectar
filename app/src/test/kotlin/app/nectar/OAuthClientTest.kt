package app.nectar

import java.io.File
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthClientTest {

    @Test
    fun `redirect scheme is the reverse-DNS form of the client_uri host`() {
        // Matrix spec (OAuth 2.0 API, client metadata): a native client's
        // private-use redirect scheme must start with client_uri's host reversed,
        // or MAS rejects dynamic registration.
        val reversedHost = URI(OAuthClient.CLIENT_URI).host.split('.').reversed().joinToString(".")
        assertTrue(
            "${OAuthClient.REDIRECT_SCHEME} should start with $reversedHost",
            OAuthClient.REDIRECT_SCHEME == reversedHost ||
                OAuthClient.REDIRECT_SCHEME.startsWith("$reversedHost."),
        )
    }

    @Test
    fun `redirect uri has no authority component`() {
        val uri = URI(OAuthClient.REDIRECT_URI)
        assertEquals(OAuthClient.REDIRECT_SCHEME, uri.scheme)
        assertEquals(null, uri.authority)
        assertFalse(OAuthClient.REDIRECT_URI.startsWith("${OAuthClient.REDIRECT_SCHEME}://"))
    }

    @Test
    fun `recognises callbacks only on our scheme`() {
        assertTrue(OAuthClient.isCallback("${OAuthClient.REDIRECT_URI}?code=abc&state=xyz"))
        assertFalse(OAuthClient.isCallback("https://example.org/?code=abc"))
        assertFalse(OAuthClient.isCallback(null))
    }

    @Test
    fun `manifest intent filter uses the redirect scheme`() {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
            .map(::File).first { it.exists() }.readText()
        assertTrue(manifest.contains("android:scheme=\"${OAuthClient.REDIRECT_SCHEME}\""))
    }
}
