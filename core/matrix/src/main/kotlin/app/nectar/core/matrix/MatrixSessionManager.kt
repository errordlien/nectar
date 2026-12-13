package app.nectar.core.matrix

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientSessionDelegate
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder

/** Thrown when the homeserver only offers login flows Nectar doesn't support yet. */
class UnsupportedLoginException(message: String) : Exception(message)

/**
 * Owns the lifecycle of the matrix-rust-sdk [Client]: password login, restoring
 * a stored session on launch, and logout.
 *
 * Each login gets its own store directory so a later multi-account build can
 * keep several clients side by side.
 */
class MatrixSessionManager(
    private val context: Context,
    private val sessionStore: SessionStore = SessionStore(context),
) {

    /** Restores the last session, or returns null if there isn't one. */
    suspend fun restore(): Client? = withContext(Dispatchers.IO) {
        val stored = sessionStore.load() ?: return@withContext null
        // Use the stored sliding sync version rather than discovering it, so
        // restoring doesn't need the network and works offline.
        val client = newBuilder(stored.dataPath, stored.cachePath, stored.session.slidingSyncVersion.toBuilder())
            .homeserverUrl(stored.session.homeserverUrl)
            .build()
        client.restoreSession(stored.session)
        client
    }

    /**
     * Logs in with username + password. [server] may be a server name
     * ("example.org", resolved via .well-known) or a full homeserver URL.
     */
    suspend fun loginWithPassword(
        server: String,
        username: String,
        password: String,
    ): Client = withContext(Dispatchers.IO) {
        val dirs = newSessionDirs()
        try {
            val client = newBuilder(dirs.data.path, dirs.cache.path)
                .serverNameOrHomeserverUrl(server.trim())
                .build()

            val details = client.homeserverLoginDetails()
            if (!details.supportsPasswordLogin()) {
                throw UnsupportedLoginException(
                    if (details.supportsOauthLogin()) {
                        "This server uses OAuth (MAS) login, which Nectar doesn't support yet."
                    } else {
                        "This server doesn't offer password login."
                    },
                )
            }

            client.login(
                username = username.trim(),
                password = password,
                initialDeviceName = DEVICE_NAME,
                deviceId = null,
            )
            sessionStore.save(StoredSession(client.session(), dirs.data.path, dirs.cache.path))
            client
        } catch (t: Throwable) {
            dirs.data.deleteRecursively()
            dirs.cache.deleteRecursively()
            throw t
        }
    }

    suspend fun logout(client: Client) = withContext(Dispatchers.IO) {
        val stored = sessionStore.load()
        // Best-effort server-side; always clear locally.
        try {
            client.logout()
        } catch (_: Exception) {
        }
        sessionStore.clear()
        stored?.let {
            File(it.dataPath).deleteRecursively()
            File(it.cachePath).deleteRecursively()
        }
    }

    private fun newBuilder(
        dataPath: String,
        cachePath: String,
        slidingSync: SlidingSyncVersionBuilder = SlidingSyncVersionBuilder.DISCOVER_STABLE,
    ): ClientBuilder =
        ClientBuilder()
            .sqliteStore(SqliteStoreBuilder(dataPath = dataPath, cachePath = cachePath))
            .slidingSyncVersionBuilder(slidingSync)
            .setSessionDelegate(sessionDelegate)
            .autoEnableCrossSigning(true)

    /** Keeps the stored session current when the SDK refreshes tokens. */
    private val sessionDelegate = object : ClientSessionDelegate {
        override fun retrieveSessionFromKeychain(userId: String): Session =
            sessionStore.load()?.session?.takeIf { it.userId == userId }
                ?: error("No stored session for $userId")

        override fun saveSessionInKeychain(session: Session) {
            val current = sessionStore.load() ?: return
            sessionStore.save(current.copy(session = session))
        }
    }

    private fun SlidingSyncVersion.toBuilder(): SlidingSyncVersionBuilder = when (this) {
        SlidingSyncVersion.NONE -> SlidingSyncVersionBuilder.NONE
        SlidingSyncVersion.UNSTABLE -> SlidingSyncVersionBuilder.UNSTABLE
        SlidingSyncVersion.STABLE -> SlidingSyncVersionBuilder.STABLE
    }

    private data class SessionDirs(val data: File, val cache: File)

    private fun newSessionDirs(): SessionDirs {
        val id = UUID.randomUUID().toString()
        val data = File(context.filesDir, "sessions/$id").apply { mkdirs() }
        val cache = File(context.cacheDir, "sessions/$id").apply { mkdirs() }
        return SessionDirs(data, cache)
    }

    private companion object {
        const val DEVICE_NAME = "Nectar Android"
    }
}
