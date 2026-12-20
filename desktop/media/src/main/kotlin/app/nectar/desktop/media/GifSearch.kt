package app.nectar.desktop.media

import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import org.json.JSONObject

/** One rendition of a GIF. */
data class GifFile(val url: String, val width: Int, val height: Int, val sizeBytes: Long?)

/** A search result: a small preview for the grid and the GIF that gets sent. */
data class GifResult(
    val id: String,
    val title: String,
    val preview: GifFile,
    val full: GifFile,
)

data class GifPage(val results: List<GifResult>, val nextPage: Int?)

/**
 * GIF search through KLIPY (api.klipy.com). Google shut down Tenor's public
 * API on 30 June 2026, and KLIPY is free with a partner key. Results are
 * sent as real GIF files, so every bridge gets an ordinary image.
 */
class KlipyClient(private val apiKey: String, private val customerId: String) {
    fun trending(page: Int = 1): GifPage = get("trending", page, null)

    fun search(query: String, page: Int = 1): GifPage =
        if (query.isBlank()) trending(page) else get("search", page, query.trim())

    private fun get(kind: String, page: Int, query: String?): GifPage {
        val params = buildList {
            add("page=$page")
            add("per_page=$PER_PAGE")
            add("customer_id=${enc(customerId)}")
            add("rating=pg-13")
            if (query != null) add("q=${enc(query)}")
        }.joinToString("&")
        val url = "$BASE/${enc(apiKey)}/gifs/$kind?$params"
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            when (code) {
                in 200..299 -> return parse(body)
                401, 403 -> throw GifSearchException("KLIPY didn't accept the API key.")
                429 -> throw GifSearchException("Too many GIF searches for this key right now. Try again in a bit.")
                else -> throw GifSearchException("KLIPY answered $code.")
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val BASE = "https://api.klipy.com/api/v1"
        private const val PER_PAGE = 24

        private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

        /** Parses a KLIPY list response; results with no usable GIF are skipped. */
        fun parse(json: String): GifPage {
            val root = JSONObject(json)
            if (!root.optBoolean("result", true)) throw GifSearchException(root.optString("message", "KLIPY returned an error."))
            val data = root.optJSONObject("data") ?: return GifPage(emptyList(), null)
            val items = data.optJSONArray("data")
            val results = ArrayList<GifResult>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (item.optString("type", "gif") == "ad") continue
                    val files = item.optJSONObject("file") ?: item.optJSONObject("files") ?: continue
                    val full = pick(files, listOf("md" to "gif", "hd" to "gif", "sm" to "gif")) ?: continue
                    val preview = pick(files, listOf("sm" to "gif", "xs" to "gif", "md" to "gif")) ?: full
                    results.add(
                        GifResult(
                            id = item.opt("id")?.toString() ?: item.optString("slug"),
                            title = item.optString("title"),
                            preview = preview,
                            full = full,
                        ),
                    )
                }
            }
            val current = data.optInt("current_page", 1)
            val next = if (data.optBoolean("has_next", false)) current + 1 else null
            return GifPage(results, next)
        }

        private fun pick(files: JSONObject, order: List<Pair<String, String>>): GifFile? {
            for ((size, format) in order) {
                val f = files.optJSONObject(size)?.optJSONObject(format) ?: continue
                val url = f.optString("url").takeIf { it.startsWith("https://") } ?: continue
                return GifFile(url, f.optInt("width"), f.optInt("height"), f.optLong("size").takeIf { it > 0 })
            }
            return null
        }
    }
}

class GifSearchException(message: String) : Exception(message)
