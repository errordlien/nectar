package app.nectar.core.matrix.search

import app.nectar.core.matrix.mentions.Mentions
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client

/**
 * The homeserver's own message search (`POST /search`), which the SDK doesn't
 * expose. It covers all history of unencrypted chats, further back than this
 * device has indexed; the server can't read encrypted ones.
 */
internal class ServerSearch(private val client: Client) {

    data class Hit(
        val roomId: String,
        val eventId: String,
        val senderId: String,
        val senderName: String?,
        val timestampMillis: Long,
        val text: String,
    )

    data class Page(val hits: List<Hit>, val nextBatch: String?)

    /** One page from [roomIds] (null for every chat), newest first, or null if the server can't be asked (offline, search disabled, rate limited). */
    suspend fun page(query: String, nextBatch: String?, roomIds: Set<String>? = null): Page? = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val session = client.session()
            val path = "/_matrix/client/v3/search" + (nextBatch?.let { "?next_batch=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            connection = URI(session.homeserverUrl.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(request(query, roomIds).toString().encodeToByteArray()) }
            if (connection.responseCode != 200) return@withContext null
            parse(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
        } catch (_: IOException) {
            null
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Exception) {
            null // signed out meanwhile, or not JSON
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 15_000
        private const val PAGE_SIZE = 20

        fun request(query: String, roomIds: Set<String>? = null): JSONObject {
            val filter = JSONObject().put("limit", PAGE_SIZE)
            if (roomIds != null) filter.put("rooms", JSONArray(roomIds.toList()))
            val events = JSONObject()
                .put("search_term", query)
                .put("keys", JSONArray(listOf("content.body")))
                .put("order_by", "recent")
                .put("filter", filter)
                // No surrounding messages, just the senders' names.
                .put("event_context", JSONObject().put("before_limit", 0).put("after_limit", 0).put("include_profile", true))
            return JSONObject().put("search_categories", JSONObject().put("room_events", events))
        }

        fun parse(response: JSONObject): Page {
            val events = response.optJSONObject("search_categories")?.optJSONObject("room_events") ?: return Page(emptyList(), null)
            val results = events.optJSONArray("results") ?: JSONArray()
            val hits = (0 until results.length()).mapNotNull { i -> results.optJSONObject(i)?.let(::hit) }
            return Page(hits, events.optString("next_batch", "").ifEmpty { null })
        }

        private fun hit(item: JSONObject): Hit? {
            val event = item.optJSONObject("result") ?: return null
            val content = event.optJSONObject("content") ?: return null
            if (event.optString("type") != "m.room.message") return null
            // An edit is its own event: point at the message it changed.
            val edited = content.optJSONObject("m.relates_to")?.takeIf { it.optString("rel_type") == "m.replace" }?.optString("event_id", "")
            val body = (content.optJSONObject("m.new_content")?.takeIf { edited != null } ?: content).optString("body", "")
            val roomId = event.optString("room_id", "")
            val eventId = edited?.ifEmpty { null } ?: event.optString("event_id", "")
            val sender = event.optString("sender", "")
            if (body.isBlank() || roomId.isEmpty() || eventId.isEmpty() || sender.isEmpty()) return null
            val profile = item.optJSONObject("context")?.optJSONObject("profile_info")?.optJSONObject(sender)
            return Hit(
                roomId = roomId,
                eventId = eventId,
                senderId = sender,
                senderName = profile?.takeUnless { it.isNull("displayname") }?.optString("displayname", "")?.ifBlank { null },
                timestampMillis = event.optLong("origin_server_ts"),
                text = Mentions.readable(body),
            )
        }
    }
}
