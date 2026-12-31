package app.nectar.core.matrix.push

import org.json.JSONObject

/** One pusher the homeserver has for the account, from `GET /_matrix/client/v3/pushers`. */
data class ServerPusher(
    val pushkey: String,
    val appId: String,
    val deviceName: String?,
    /** The push gateway the homeserver posts to (http pushers only). */
    val gatewayUrl: String?,
    val format: String?,
    /** The device it was registered from, on servers that say. */
    val deviceId: String? = null,
    /** What the app asked to get with every push. */
    val defaultPayload: Map<String, Any> = emptyMap(),
) {
    companion object {
        fun parseList(body: String): List<ServerPusher> {
            val array = JSONObject(body).optJSONArray("pushers") ?: return emptyList()
            return (0 until array.length()).mapNotNull { i ->
                val p = array.optJSONObject(i) ?: return@mapNotNull null
                val data = p.optJSONObject("data")
                ServerPusher(
                    pushkey = p.optString("pushkey"),
                    appId = p.optString("app_id"),
                    deviceName = p.optString("device_display_name").ifBlank { null },
                    gatewayUrl = data?.optString("url")?.ifBlank { null },
                    format = data?.optString("format")?.ifBlank { null },
                    deviceId = (p.optString("device_id").ifBlank { p.optString("org.matrix.msc3881.device_id") }).ifBlank { null },
                    defaultPayload = data?.optJSONObject("default_payload")?.let { all -> all.keys().asSequence().associateWith { all.get(it) } }.orEmpty(),
                )
            }
        }
    }
}
