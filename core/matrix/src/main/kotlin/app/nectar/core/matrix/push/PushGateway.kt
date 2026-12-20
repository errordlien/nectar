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

    /**
     * Explains a gateway's non-2xx answer to the troubleshooter's test push,
     * in words the user can act on.
     *
     * Sygnal answers 502 with an empty body when Google (or Apple) refused
     * the push outright: FCM said 400, 401 or 403. A reverse proxy that
     * can't reach Sygnal also answers 502, usually with an HTML page or its
     * own Server header. Sygnal runs on Twisted, so a `TwistedWeb` Server
     * header means the answer came from Sygnal itself.
     *
     * [server] is the response's Server header, [firebaseProject] the
     * Firebase project id this build uses (Google push only).
     */
    fun explainFailure(
        code: Int,
        body: String,
        server: String?,
        google: Boolean,
        firebaseProject: String? = null,
    ): String {
        val fromSygnal = server?.startsWith("TwistedWeb", ignoreCase = true) == true
        val otherServer = server?.takeIf { it.isNotBlank() && !fromSygnal }
        val html = body.contains("<html", ignoreCase = true) || body.contains("<!doctype", ignoreCase = true)
        val via = otherServer?.let { " ($it)" } ?: ""
        val detail = summarise(body)?.let { " It said: \"$it\"" } ?: ""
        val project = firebaseProject?.takeIf { it.isNotBlank() }
        return when {
            code == 502 && body.isBlank() && google && (fromSygnal || otherServer == null) -> {
                val who = if (fromSygnal) "Sygnal answered" else "Most likely Sygnal answered"
                "$who 502 with no body, which is what it does when Google's FCM refuses the push. " +
                    "Sygnal's log says why: \"401 from server\" means its service-account key is wrong or revoked, " +
                    "\"403 from server\" means the project_id or key is for a different Firebase project" +
                    (project?.let { " (this build uses $it)" } ?: "") +
                    " or the Firebase Cloud Messaging API is off, and \"400 from server\" means Google rejected this phone's token." +
                    if (fromSygnal) "" else " If the log shows no request at all, your reverse proxy couldn't reach Sygnal instead."
            }
            code in 502..504 && !fromSygnal ->
                "Your reverse proxy$via couldn't reach the push gateway (error $code). Check the " +
                    (if (google) "Sygnal" else "gateway") +
                    " container is running and the proxy sends /_matrix/push/ to its address and port" +
                    (if (google) " (Sygnal listens on 5000 by default)" else "") +
                    ".$detail"
            code == 404 || code == 405 ->
                "Nothing at this URL handles pushes (error $code$via): the reverse proxy needs to send /_matrix/push/ to " +
                    (if (google) "Sygnal" else "the gateway") + " rather than to Synapse or a web page."
            code == 500 && fromSygnal && google ->
                "Sygnal hit an error handling it (500). Check Sygnal's log: often it couldn't read or refresh the " +
                    "service-account key, or the server's clock is wrong."
            fromSygnal ->
                "Sygnal answered $code.${if (html) "" else detail} Check Sygnal's log for this request."
            else -> "The gateway answered $code$via.$detail"
        }
    }

    /** First readable part of an error body: tags stripped, whitespace collapsed, capped. */
    private fun summarise(body: String): String? {
        val text = body
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isEmpty()) return null
        return if (text.length > 160) text.take(157).trimEnd() + "..." else text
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
