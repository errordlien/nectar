package app.nectar.core.matrix.settings

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client

/** Sections in the account data of [client]'s account. */
internal class AccountDataSettings(private val client: Client) : SettingsStore {
    private val server = ServerAccountData(client)

    override suspend fun cached(section: String): String? = client.accountData(PREFIX + section)

    /** The SDK only reads its own copy, which is empty just after signing in. */
    override suspend fun fetch(section: String): String? = server.fetch(PREFIX + section)

    override suspend fun store(section: String, json: String) = client.setAccountData(PREFIX + section, json)

    private companion object {
        const val PREFIX = "net.hive.settings."
    }
}

/** Account data straight from the homeserver, which the SDK has no call for. */
internal class ServerAccountData(private val client: Client) {
    /** The JSON of [type], or null if nothing is stored. */
    suspend fun fetch(type: String): String? = withContext(Dispatchers.IO) {
        val session = client.session()
        val path = "/_matrix/client/v3/user/${URLEncoder.encode(session.userId, "UTF-8")}/account_data/${URLEncoder.encode(type, "UTF-8")}"
        val connection = URI(session.homeserverUrl.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.use { it.readBytes().decodeToString() }
                404 -> {
                    // A proxy's own 404 doesn't mean that nothing is stored.
                    val body = connection.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                    if ("M_NOT_FOUND" in body) null else throw IOException("The server answered 404")
                }
                else -> throw IOException("The server answered $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
    }
}
