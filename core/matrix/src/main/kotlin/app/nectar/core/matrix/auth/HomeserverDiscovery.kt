package app.nectar.core.matrix.auth

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A single sign-on provider the homeserver lists under `m.login.sso` (e.g. Authentik, Google). */
data class IdentityProvider(
    val id: String,
    val name: String,
    /** `mxc://` icon, if the server gave one. */
    val icon: String? = null,
    /** Well-known brand ("google", "github", "apple", ...) per MSC2858, if any. */
    val brand: String? = null,
)

/** What `GET /_matrix/client/v3/login` advertises. */
data class LoginFlows(
    val password: Boolean,
    val sso: Boolean,
    val identityProviders: List<IdentityProvider>,
)

/** One step of homeserver discovery and how it went, for the error report. */
data class DiscoveryAttempt(val target: String, val outcome: String)

/** No candidate address led to a usable homeserver. [attempts] says what each one returned. */
class HomeserverNotFoundException(
    val input: String,
    val attempts: List<DiscoveryAttempt>,
) : Exception(
    buildString {
        append("Couldn't find a Matrix homeserver for \"").append(input).append("\".")
        for (a in attempts) append("\n• ").append(a.target).append(": ").append(a.outcome)
    },
)

/**
 * Plain-HTTP helpers for homeserver discovery and login-flow detection.
 *
 * matrix-rust-sdk's `serverNameOrHomeserverUrl` does the real discovery (the
 * same call Element X makes). These helpers back it up: when the SDK can't
 * resolve the input, Nectar reads `.well-known/matrix/client` itself, more
 * leniently (following redirects, ignoring the content type), and tries the
 * common `matrix.` subdomain, so a slightly off reverse-proxy setup still works
 * and a broken one produces a report that says exactly what's wrong.
 *
 * The SDK also doesn't expose the SSO identity provider list, so [loginFlows]
 * fetches it.
 */
object HomeserverDiscovery {

    private const val TIMEOUT_MS = 10_000

    /**
     * Cleans what the user typed: trims, takes the server part of a full
     * Matrix ID (`@alice:example.com`), and drops trailing slashes.
     */
    fun normalizeInput(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("@") && s.contains(':')) s = s.substringAfter(':')
        return s.trimEnd('/')
    }

    /** True if [input] is a URL (has a scheme), not a bare server name. */
    fun isUrl(input: String): Boolean =
        input.startsWith("https://", ignoreCase = true) || input.startsWith("http://", ignoreCase = true)

    /** The host part of [input], whether it's a URL or a server name (with optional port). */
    fun hostOf(input: String): String =
        if (isUrl(input)) {
            runCatching { URI(input).host }.getOrNull() ?: input.substringAfter("://").substringBefore('/')
        } else {
            input.substringBefore('/').substringBefore(':')
        }

    /** The `.well-known/matrix/client` URL for a server name (keeping any explicit port). */
    fun wellKnownUrl(input: String): String {
        val authority = if (isUrl(input)) input.substringAfter("://").substringBefore('/') else input.substringBefore('/')
        return "https://$authority/.well-known/matrix/client"
    }

    /**
     * Fallback homeserver URLs to try, in order, after the SDK's own lookup
     * failed: the well-known `base_url` (if Nectar could read it), then
     * `https://matrix.<host>`.
     */
    fun fallbackCandidates(input: String, wellKnownBaseUrl: String?): List<String> {
        val out = LinkedHashSet<String>()
        wellKnownBaseUrl?.trimEnd('/')?.let { out += it }
        val host = hostOf(input)
        if (host.isNotEmpty() && !host.startsWith("matrix.")) out += "https://matrix.$host"
        out.remove(input.trimEnd('/'))
        return out.toList()
    }

    /** Result of reading `.well-known/matrix/client` ourselves. */
    sealed interface WellKnown {
        data class Found(val baseUrl: String) : WellKnown
        data class Problem(val description: String) : WellKnown
    }

    /** Pulls `m.homeserver.base_url` out of a well-known body, or explains why it can't. */
    fun parseWellKnown(body: String): WellKnown {
        val json = try {
            JSONObject(body.trim().removePrefix("﻿"))
        } catch (_: Exception) {
            val start = body.trimStart().take(40).replace('\n', ' ')
            return WellKnown.Problem("isn't JSON (starts with \"$start\")")
        }
        val hs = json.optJSONObject("m.homeserver")
            ?: return WellKnown.Problem("has no \"m.homeserver\" object")
        val base = hs.optString("base_url", "").trim()
        if (base.isEmpty()) return WellKnown.Problem("has no \"m.homeserver\".\"base_url\"")
        if (!isUrl(base)) return WellKnown.Problem("base_url \"$base\" isn't an http(s) URL")
        return WellKnown.Found(base.trimEnd('/'))
    }

    /** Fetches and parses the well-known file for [input]. Never throws. */
    suspend fun fetchWellKnown(input: String): WellKnown = withContext(Dispatchers.IO) {
        val url = wellKnownUrl(input)
        when (val r = get(url)) {
            is Http.Ok -> parseWellKnown(r.body)
            is Http.Status -> WellKnown.Problem("returned HTTP ${r.code}")
            is Http.Failed -> WellKnown.Problem(r.reason)
        }
    }

    /**
     * Parses a `GET /_matrix/client/v3/login` response. Handles the stable
     * `identity_providers` field and the old `org.matrix.msc2858.identity_providers`.
     */
    fun parseLoginFlows(body: String): LoginFlows {
        val flows = JSONObject(body).optJSONArray("flows")
        var password = false
        var sso = false
        val idps = mutableListOf<IdentityProvider>()
        if (flows != null) {
            for (i in 0 until flows.length()) {
                val flow = flows.optJSONObject(i) ?: continue
                when (flow.optString("type")) {
                    "m.login.password" -> password = true
                    "m.login.sso", "m.login.cas" -> {
                        sso = true
                        val list = flow.optJSONArray("identity_providers")
                            ?: flow.optJSONArray("org.matrix.msc2858.identity_providers")
                        if (list != null) {
                            for (j in 0 until list.length()) {
                                val p = list.optJSONObject(j) ?: continue
                                val id = p.optString("id", "").ifBlank { null } ?: continue
                                if (idps.any { it.id == id }) continue
                                idps += IdentityProvider(
                                    id = id,
                                    name = p.optString("name", "").ifBlank { id },
                                    icon = p.optString("icon", "").ifBlank { null },
                                    brand = p.optString("brand", "").ifBlank { null },
                                )
                            }
                        }
                    }
                }
            }
        }
        return LoginFlows(password = password, sso = sso, identityProviders = idps)
    }

    /** Fetches the login flows from [homeserverUrl]; null if the request failed. */
    suspend fun loginFlows(homeserverUrl: String): LoginFlows? = withContext(Dispatchers.IO) {
        when (val r = get(homeserverUrl.trimEnd('/') + "/_matrix/client/v3/login")) {
            is Http.Ok -> runCatching { parseLoginFlows(r.body) }.getOrNull()
            else -> null
        }
    }

    private sealed interface Http {
        data class Ok(val body: String) : Http
        data class Status(val code: Int) : Http
        data class Failed(val reason: String) : Http
    }

    /** GET that follows up to 5 redirects, including across hosts. */
    private fun get(start: String): Http {
        var url = start
        repeat(6) {
            val conn = try {
                URI(url).toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                return Http.Failed("bad address ($url)")
            }
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return Http.Status(code)
                    url = URI(url).resolve(location).toString()
                    return@repeat
                }
                if (code != 200) return Http.Status(code)
                return Http.Ok(conn.inputStream.bufferedReader().use { it.readText() })
            } catch (e: IOException) {
                return Http.Failed(describe(e))
            } finally {
                conn.disconnect()
            }
        }
        return Http.Failed("too many redirects")
    }

    private fun describe(e: IOException): String = when (e) {
        is java.net.UnknownHostException -> "host not found in DNS"
        is java.net.SocketTimeoutException -> "timed out"
        is java.net.ConnectException -> "connection refused"
        is javax.net.ssl.SSLException -> "TLS error (${e.message ?: e.javaClass.simpleName})"
        else -> e.message ?: e.javaClass.simpleName
    }
}
