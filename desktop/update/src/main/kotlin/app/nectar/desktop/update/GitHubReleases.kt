package app.nectar.desktop.update

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONObject

/** The repo can't be read: it's private and there's no key, or the key was refused. */
class KeyNeededException(val rejected: Boolean) : Exception("GitHub key needed")

/** A published release: where to read about it and its files' API addresses. */
data class Release(val pageUrl: String, val assets: Map<String, String>)

/**
 * Reads releases of [repo] through GitHub's REST API. A private repo needs a
 * key ([token]) with read access to its contents; a public one needs none.
 */
class GitHubReleases(
    private val repo: String,
    private val token: () -> String?,
    private val api: String = "https://api.github.com",
) {
    /** The channel's current release, or null while there isn't one (nightlies are recreated on every build). */
    fun current(channel: String): Release? {
        val path = if (channel == "nightly") "tags/nightly" else "latest"
        val json = getJson("$api/repos/$repo/releases/$path")
        if (json == null) {
            // GitHub also answers 404 for a private repo you can't see.
            if (getJson("$api/repos/$repo") == null) throw KeyNeededException(rejected = token() != null)
            return null
        }
        val assets = json.getJSONArray("assets")
        return Release(
            pageUrl = json.getString("html_url"),
            assets = (0 until assets.length()).map(assets::getJSONObject)
                .associate { it.getString("name") to it.getString("url") },
        )
    }

    fun readSmall(assetUrl: String): ByteArray = open(assetUrl) { input, _ ->
        input.readNBytes(MAX_SMALL + 1).also { if (it.size > MAX_SMALL) throw IOException("Unexpectedly large file") }
    }

    /** Streams an asset. GitHub redirects to its storage host, which must not see the key. */
    fun <T> open(assetUrl: String, read: (InputStream, Long) -> T): T {
        var url = assetUrl
        repeat(MAX_REDIRECTS) {
            val connection = connect(url, "application/octet-stream")
            try {
                when (val code = connection.responseCode) {
                    200 -> return connection.inputStream.use { read(it, connection.contentLengthLong) }
                    301, 302, 303, 307, 308 ->
                        url = URI(url).resolve(connection.getHeaderField("Location") ?: throw IOException("Bad redirect")).toString()
                    401 -> throw KeyNeededException(rejected = true)
                    else -> throw IOException("GitHub answered $code")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun getJson(url: String): JSONObject? {
        val connection = connect(url, "application/vnd.github+json")
        try {
            return when (val code = connection.responseCode) {
                200 -> JSONObject(connection.inputStream.use { it.readBytes() }.decodeToString())
                404 -> null
                401 -> throw KeyNeededException(rejected = true)
                403, 429 -> throw IOException("GitHub refused the request ($code). It may be rate limiting; try again later.")
                else -> throw IOException("GitHub answered $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun connect(url: String, accept: String): HttpURLConnection {
        val uri = URI(url)
        // Plain HTTP only to this machine, which is how the update test runs.
        if (uri.scheme != "https" && uri.host != "127.0.0.1") throw IOException("Refusing an insecure address")
        return (uri.toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "Nectar-Windows")
            val base = URI(api)
            if (uri.scheme == base.scheme && uri.host == base.host && uri.port == base.port) {
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                token()?.let { setRequestProperty("Authorization", "Bearer $it") }
            }
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val MAX_SMALL = 64 * 1024
    }
}
