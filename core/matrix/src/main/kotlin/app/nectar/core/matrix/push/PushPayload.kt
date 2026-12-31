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
    /** Which of this device's accounts it's for; null from a pusher registered before there could be several. */
    val slotId: String? = null,
    /** Another of the person's devices asks to be verified, and wants Nectar awake to hear it. See [PhoneWaker]. */
    val wakesToVerify: Boolean = false,
) {
    val isBadgeOnly: Boolean get() = roomId == null || eventId == null

    companion object {
        /** Our own field in the pusher's default payload. */
        internal const val KEY_SLOT = "nectar_account"

        /** Why another device pushes to this one, in the same place. Swarm sends it too, so it can't change. */
        internal const val KEY_WAKE = "nectar_wake"
        internal const val WAKE_TO_VERIFY = "verify"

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
            // The pusher's data, which holds our default payload, comes with each device.
            val ours = notification.optJSONArray("devices")?.optJSONObject(0)
                ?.optJSONObject("data")?.optJSONObject("default_payload")
            val wakes = ours?.optString(KEY_WAKE) == WAKE_TO_VERIFY
            if (roomId == null && eventId == null && unread == null && !wakes) return null
            return PushPayload(roomId, eventId, unread, ours?.optString(KEY_SLOT)?.ifBlank { null }, wakes)
        }

        /**
         * Parses an FCM data message as Sygnal sends it: the notification's
         * fields flattened into string key/values (`event_id`, `room_id`,
         * `unread`, `prio`, …). Returns null for anything else.
         */
        fun fromData(data: Map<String, String>): PushPayload? {
            val roomId = data["room_id"]?.ifBlank { null }
            val eventId = data["event_id"]?.ifBlank { null }
            val unread = data["unread"]?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
            val wakes = data[KEY_WAKE] == WAKE_TO_VERIFY
            if (roomId == null && eventId == null && unread == null && !wakes) return null
            return PushPayload(roomId, eventId, unread, data[KEY_SLOT]?.ifBlank { null }, wakes)
        }
    }
}
