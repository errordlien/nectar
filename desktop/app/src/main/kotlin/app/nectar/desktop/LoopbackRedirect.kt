package app.nectar.desktop

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import org.matrix.rustcomponents.sdk.OAuthConfiguration

/**
 * Catches the browser coming back from OAuth (Matrix Authentication Service)
 * or legacy SSO login.
 *
 * Android uses a private-use URI scheme for this; desktop apps use a loopback
 * redirect instead (RFC 8252 section 7.3), which Matrix's OAuth profile allows
 * for native clients: a tiny HTTP server on 127.0.0.1 with a port picked at
 * start-up. Nothing outside this PC can reach it.
 */
class LoopbackRedirect(private val onCallback: (String) -> Unit) : AutoCloseable {

    private val server: HttpServer = HttpServer.create(
        InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
        0,
    )

    val port: Int get() = server.address.port
    val oauthRedirectUri: String get() = "http://127.0.0.1:$port$OAUTH_PATH"
    val ssoRedirectUri: String get() = "http://127.0.0.1:$port$SSO_PATH"

    init {
        listOf(OAUTH_PATH, SSO_PATH).forEach { path ->
            server.createContext(path) { exchange ->
                val query = exchange.requestURI.rawQuery
                val url = "http://127.0.0.1:$port$path" + if (query != null) "?$query" else ""
                val body = DONE_PAGE.encodeToByteArray()
                exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
                if (query != null) onCallback(url)
            }
        }
        server.executor = Executors.newSingleThreadExecutor { Thread(it, "nectar-login-redirect").apply { isDaemon = true } }
        server.start()
    }

    /** How Nectar registers itself with OAuth servers; mirrors the Android OAuthClient. */
    fun oauthConfiguration() = OAuthConfiguration(
        clientName = "Nectar",
        redirectUri = oauthRedirectUri,
        clientUri = CLIENT_URI,
        logoUri = null,
        tosUri = null,
        policyUri = null,
        staticRegistrations = emptyMap(),
    )

    override fun close() = server.stop(0)

    private companion object {
        const val CLIENT_URI = "https://errordlien.github.io/nectar"
        const val OAUTH_PATH = "/oauth-callback"
        const val SSO_PATH = "/sso-callback"

        val DONE_PAGE = """
            <!doctype html><html><head><meta charset="utf-8"><title>Nectar</title>
            <style>body{font-family:system-ui,sans-serif;background:#fff8f3;color:#2c1600;display:flex;
            align-items:center;justify-content:center;height:100vh;margin:0}div{text-align:center}</style></head>
            <body><div><h2>You're signed in to Nectar</h2><p>You can close this tab and go back to the app.</p></div></body></html>
        """.trimIndent()
    }
}
