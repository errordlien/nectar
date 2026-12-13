package app.nectar.core.matrix.push

import org.json.JSONObject

/**
 * One push from the homeserver, as relayed by a Matrix push gateway.
 *
 * Nectar registers its pusher with `format: event_id_only`, so the payload
 * never carries message content, only which event to fetch. A push without an
 * event id is a badge update (the user read something on another device).
 */
data class PushPayload(
    val roomId: String?,
    val eventId: String?,
    /** Unread count across all rooms, if the server sent one. */
    val unread: Int?,
) {
    val isBadgeOnly: Boolean get() = roomId == null || eventId == null

    companion object {
        /**
         * Parses the gateway's body: the push gateway API's
         * `{"notification": {...}}` envelope, or the bare notification object
         * that some gateways forward. Returns null for anything else.
         */
        fun parse(body: String): PushPayload? {
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                return null
            }
            val notification = json.optJSONObject("notification") ?: json
            val roomId = notification.optString("room_id").ifBlank { null }
            val eventId = notification.optString("event_id").ifBlank { null }
            val unread = notification.optJSONObject("counts")
                ?.takeIf { it.has("unread") }
                ?.optInt("unread", -1)
                ?.takeIf { it >= 0 }
            if (roomId == null && eventId == null && unread == null) return null
            return PushPayload(roomId, eventId, unread)
        }
    }
}
