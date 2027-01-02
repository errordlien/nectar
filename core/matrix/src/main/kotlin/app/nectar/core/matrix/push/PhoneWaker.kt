package app.nectar.core.matrix.push

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Client

/**
 * Wakes Nectar on the person's phones so it hears a verification request.
 *
 * Homeservers push for messages in chats, never for verification requests,
 * which go straight from device to device. A phone where Nectar is closed
 * would only find out the next time it's opened. So the device that asks also
 * pushes: it looks up where the account's own phones get their pushes, and
 * posts there what the homeserver would for a message. The push says only
 * "look for a request" ([PushPayload.wakesToVerify]). What the phone then
 * shows comes from the request itself, so a forged push shows nothing.
 *
 * Swarm sends the same push; see its PhoneWaker.
 */
internal class PhoneWaker(private val client: Client) {

    /** True if a push gateway took it for at least one phone. */
    suspend fun wake(): Boolean = withContext(Dispatchers.IO) {
        val phones = runCatching { client.pushers() }.getOrNull().orEmpty().filter { wants(it, client.deviceId()) }
        coroutineScope { phones.map { async { runCatching { post(it) }.getOrDefault(false) } }.awaitAll() }.any { it }
    }

    private fun post(phone: ServerPusher): Boolean {
        val connection = URL(phone.gatewayUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body(phone).toByteArray()) }
            if (connection.responseCode !in 200..299) return false
            return took(connection.inputStream.bufferedReader().use { it.readText() }, phone.pushkey)
        } finally {
            connection.disconnect()
        }
    }

    internal companion object {
        private const val NO_ROOM = "!verify"

        /** Other apps wouldn't know what to do with it, and this device needs no waking. */
        fun wants(pusher: ServerPusher, ownDevice: String): Boolean =
            pusher.appId in MatrixPush.APP_IDS && pusher.deviceId != ownDevice && pusher.gatewayUrl?.let(PushGateway::isValidUrl) == true

        /**
         * No event: older versions of Nectar then ignore it rather
         * than announce a message. Our field goes in the pusher's payload,
         * which every gateway passes on. Sygnal, which passes things on to
         * Google, throws away what has no room, event or count without saying
         * so, which is what the made-up room in there is for.
         */
        fun body(pusher: ServerPusher): String {
            val payload = JSONObject(pusher.defaultPayload.orEmpty() + mapOf(PushPayload.KEY_WAKE to PushPayload.WAKE_TO_VERIFY, "room_id" to NO_ROOM))
            val device = JSONObject()
                .put("app_id", pusher.appId)
                .put("pushkey", pusher.pushkey)
                .put("data", JSONObject().put("format", "event_id_only").put("default_payload", payload))
            return JSONObject().put("notification", JSONObject().put("prio", "high").put("devices", JSONArray().put(device))).toString()
        }

        fun took(answer: String, pushkey: String): Boolean {
            val rejected = runCatching { JSONObject(answer).optJSONArray("rejected") }.getOrNull() ?: return true
            return (0 until rejected.length()).none { rejected.optString(it) == pushkey }
        }
    }
}

/**
 * The pushers the homeserver holds for this account (`GET /pushers`). The SDK
 * has no call for it, so this is a plain authenticated request.
 */
internal suspend fun Client.pushers(): List<ServerPusher> = withContext(Dispatchers.IO) {
    val token = session().accessToken
    val base = homeserver().trimEnd('/')
    val connection = URL("$base/_matrix/client/v3/pushers").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Authorization", "Bearer $token")
        val code = connection.responseCode
        if (code != 200) error("The homeserver answered $code")
        ServerPusher.parseList(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
        connection.disconnect()
    }
}
