package app.nectar.core.matrix.push

import java.net.URI
import org.json.JSONObject

/**
 * Finds the Matrix push gateway for a UnifiedPush endpoint.
 *
 * Homeservers can't post to a UnifiedPush endpoint directly: they talk to a
 * Matrix push gateway, which forwards to the endpoint. Many push servers
 * (ntfy, NextPush, Sunup) are their own gateway, which they advertise at
 * `<endpoint origin>/_matrix/push/v1/notify`. If the user's push server
 * doesn't, Nectar falls back to UnifiedPush's public gateway, which only
 * relays the encrypted-or-id-only payload and never sees message content.
 *
 * See https://unifiedpush.org/users/gateway/
 */
object PushGateway {

    const val NOTIFY_PATH = "/_matrix/push/v1/notify"

    /** UnifiedPush's public Matrix gateway (common-proxies). */
    const val FALLBACK = "https://matrix.gateway.unifiedpush.org$NOTIFY_PATH"

    /**
     * The URL to probe for [endpoint]: same scheme, host and port, with the
     * path and query replaced. Null if the endpoint isn't an http(s) URL.
     */
    fun discoveryUrl(endpoint: String): String? {
        val uri = try {
            URI(endpoint.trim())
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host ?: return null
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        return "$scheme://$hostPart$port$NOTIFY_PATH"
    }

    /**
     * Where Nectar expects the Google (FCM) gateway by default: the
     * homeserver's own origin at [NOTIFY_PATH]. Synapse doesn't serve that
     * path, so a reverse proxy can route it to Sygnal and the app needs no
     * setup. Null if [homeserver] isn't an http(s) URL.
     */
    fun forHomeserver(homeserver: String): String? = discoveryUrl(homeserver)

    /** True if [url] looks like a usable gateway URL (http or https, with a host). */
    fun isValidUrl(url: String): Boolean {
        val uri = try {
            URI(url.trim())
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        return (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
    }

    /** True if [body] is a discovery response saying this server is a Matrix gateway. */
    fun isMatrixGateway(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        return try {
            JSONObject(body).optJSONObject("unifiedpush")?.optString("gateway") == "matrix"
        } catch (_: Exception) {
            false
        }
    }
}
