package app.nectar.core.matrix.honeycomb

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client

/** A failed call, with the message Honeycomb or the bridge gave. */
class HoneycombException(message: String, val status: Int = 0) : IOException(message)

/** How calls reach Honeycomb; swapped out in tests. */
fun interface HoneycombTransport {
    /** Returns the status and body. [token] is null for unauthenticated calls. */
    fun request(method: String, url: String, token: String?, body: String?, timeoutMs: Int): Pair<Int, String>
}

/**
 * Honeycomb's client API, for servers that run Honeycomb. It forwards bridge
 * logins as the signed-in person, so Nectar can connect WhatsApp, Signal,
 * Messenger and the rest without the person opening Honeycomb's web page.
 *
 * Found at `<homeserver>/_honeycomb/client/v1`, or wherever the server's
 * `.well-known/matrix/client` points with `net.hive.honeycomb.api`, which has
 * to be https. Every call carries the session's own Matrix access token.
 */
class Honeycomb internal constructor(
    private val homeserverUrl: () -> String,
    private val serverName: String,
    private val accessToken: () -> String,
    private val transport: HoneycombTransport = UrlConnectionTransport,
    private val download: (url: String, token: String) -> Pair<Int, ByteArray> = UrlConnectionTransport::download,
) {
    internal constructor(client: Client, userId: String) : this(
        homeserverUrl = { client.session().homeserverUrl },
        serverName = userId.substringAfter(':'),
        accessToken = { client.session().accessToken },
    )

    @Volatile private var api: String? = null

    /** The API base, or null when this server doesn't run Honeycomb (or it isn't published yet). */
    suspend fun discover(): String? = withContext(Dispatchers.IO) {
        api?.let { return@withContext it }
        val candidates = buildList {
            add(homeserverUrl().trimEnd('/') + PATH)
            runCatching {
                val (status, body) = transport.request("GET", "https://$serverName/.well-known/matrix/client", null, null, SHORT_TIMEOUT_MS)
                if (status == 200) JSONObject(body).optJSONObject("net.hive.honeycomb")?.optStringOrNull("api")?.takeIf(::isSecure)?.let { add(it.trimEnd('/')) }
            }
        }.distinct()
        for (base in candidates) {
            val ok = runCatching {
                val (status, body) = transport.request("GET", "$base/info", null, null, SHORT_TIMEOUT_MS)
                status == 200 && JSONObject(body).optString("name") == "honeycomb"
            }.getOrDefault(false)
            if (ok) {
                api = base
                return@withContext base
            }
        }
        null
    }

    suspend fun bridges(): List<HoneycombBridge> = call("GET", "/bridges").optJSONArray("bridges").objects().map {
        HoneycombBridge(it.optString("id"), it.optString("type"), it.optString("title"), it.optStringOrNull("loginHint"))
    }

    suspend fun whoami(bridge: String): BridgeWhoami = BridgeWhoami.parse(provision(bridge, "GET", "whoami"))

    suspend fun startLogin(bridge: String, flow: String): LoginStep =
        LoginStep.parse(provision(bridge, "POST", "login/start/${enc(flow)}", JSONObject().put("client_capabilities", org.json.JSONArray())))

    /** Sends a form or cookie step's values. */
    suspend fun submit(bridge: String, step: LoginStep, values: Map<String, String>): LoginStep =
        LoginStep.parse(provision(bridge, "POST", stepPath(step), JSONObject(values as Map<*, *>)))

    /** Waits for a display step to move on (the QR code scanned, the code typed). A long poll. */
    suspend fun wait(bridge: String, step: LoginStep): LoginStep =
        LoginStep.parse(provision(bridge, "POST", stepPath(step), JSONObject(), WAIT_TIMEOUT_MS))

    suspend fun cancel(bridge: String, loginId: String) {
        runCatching { provision(bridge, "POST", "login/cancel/${enc(loginId)}") }
    }

    suspend fun logout(bridge: String, accountId: String) {
        provision(bridge, "POST", "logout/${enc(accountId)}")
    }

    /**
     * What one of the person's apps keeps here under [name], as it was stored
     * (apps encrypt it first), or the JSON list of everything for "". Null if
     * there's nothing, or this server has no storage for apps.
     */
    internal suspend fun stored(app: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        val base = discover() ?: return@withContext null
        val (status, bytes) = download("$base/store/$app" + if (name.isEmpty()) "" else "/${enc(name)}", accessToken())
        when (status) {
            200 -> bytes
            404 -> null
            else -> throw HoneycombException("Honeycomb answered $status", status)
        }
    }

    private fun stepPath(step: LoginStep) = "login/step/${enc(step.loginId)}/${enc(step.stepId)}/${step.type}"

    private suspend fun provision(bridge: String, method: String, path: String, body: JSONObject? = null, timeout: Int = TIMEOUT_MS) =
        call(method, "/bridges/${enc(bridge)}/provision/v3/$path", body, timeout)

    private suspend fun call(method: String, path: String, body: JSONObject? = null, timeout: Int = TIMEOUT_MS): JSONObject =
        withContext(Dispatchers.IO) {
            val base = discover() ?: throw HoneycombException("This server doesn't run Honeycomb")
            val (status, text) = transport.request(method, base + path, accessToken(), body?.toString(), timeout)
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (status !in 200..299) {
                val msg = json?.optStringOrNull("error") ?: json?.optStringOrNull("message") ?: "Honeycomb answered $status"
                throw HoneycombException(msg, status)
            }
            json ?: JSONObject()
        }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        const val PATH = "/_honeycomb/client/v1"
        private const val SHORT_TIMEOUT_MS = 8_000
        private const val TIMEOUT_MS = 30_000
        /** The access token goes to this address, so it must never travel in the clear. */
        private fun isSecure(url: String): Boolean =
            runCatching { URI(url) }.getOrNull()?.let { it.scheme.equals("https", ignoreCase = true) && it.host != null } == true

        /** Bridges hold a QR step open for a few minutes. */
        private const val WAIT_TIMEOUT_MS = 6 * 60_000
    }
}

internal object UrlConnectionTransport : HoneycombTransport {
    /** Honeycomb takes files up to 32 MB. */
    private const val MAX_DOWNLOAD = 40 shl 20

    /** A file, which [request] would damage by reading it as text. */
    fun download(url: String, token: String): Pair<Int, ByteArray> {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            val status = connection.responseCode
            if (status != 200) return status to ByteArray(0)
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(64 shl 10)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_DOWNLOAD) throw IOException("The answer is too big")
                }
            }
            return status to out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    override fun request(method: String, url: String, token: String?, body: String?, timeoutMs: Int): Pair<Int, String> {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.encodeToByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            return status to (stream?.use { it.readBytes().decodeToString() } ?: "")
        } finally {
            connection.disconnect()
        }
    }
}
