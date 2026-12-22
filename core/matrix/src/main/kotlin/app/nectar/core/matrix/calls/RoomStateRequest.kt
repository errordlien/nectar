package app.nectar.core.matrix.calls

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client

/** Reads one raw state event; the SDK only hands out parsed ones, which drop unknown fields. */
internal class RoomStateRequest(private val client: Client) {

    suspend fun content(roomId: String, type: String): String = withContext(Dispatchers.IO) {
        val session = client.session()
        val path = "/_matrix/client/v3/rooms/${URLEncoder.encode(roomId, "UTF-8")}/state/$type/"
        val connection = URL(session.homeserverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            if (connection.responseCode != 200) throw IOException("The server answered ${connection.responseCode}")
            connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
    }
}
