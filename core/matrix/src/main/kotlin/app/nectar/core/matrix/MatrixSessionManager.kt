package app.nectar.core.matrix

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientSessionDelegate
import org.matrix.rustcomponents.sdk.OAuthConfiguration
import org.matrix.rustcomponents.sdk.OAuthException
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import uniffi.matrix_sdk.BackupDownloadStrategy
import uniffi.matrix_sdk.OAuthAuthorizationData
import uniffi.matrix_sdk_crypto.CollectStrategy
import uniffi.matrix_sdk_crypto.DecryptionSettings
import uniffi.matrix_sdk_crypto.TrustRequirement

/** Thrown when the homeserver offers no login flow Nectar supports. */
class UnsupportedLoginException(message: String) : Exception(message)

/** An OAuth redirect that belongs to an earlier, replaced attempt; safe to ignore. */
class StaleOauthCallbackException : Exception("OAuth callback is for an earlier sign-in attempt")

/**
 * A login in progress against one homeserver. Created by
 * [MatrixSessionManager.discover]; finish it with password or OAuth login, or
 * throw it away with [MatrixSessionManager.abandon].
 *
 * It holds a live [Client] (and its store directories) because the OAuth
 * callback must be completed on the same client that built the authorization
 * URL.
 */
class PendingLogin internal constructor(
    internal val client: Client,
    internal val dataDir: File,
    internal val cacheDir: File,
    /** The resolved homeserver URL, for display. */
    val homeserver: String,
    val supportsPassword: Boolean,
    val supportsOauth: Boolean,
) {
    internal var oauthData: OAuthAuthorizationData? = null
}

/**
 * Owns the lifecycle of the matrix-rust-sdk [Client]: homeserver discovery,
 * password and OAuth (Matrix Authentication Service) login, restoring a stored
 * session on launch, and logout.
 *
 * Each login gets its own store directory so a later multi-account build can
 * keep several clients side by side.
 */
class MatrixSessionManager(
    private val context: Context,
    private val oauthConfiguration: OAuthConfiguration,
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
     * Resolves [server] (a server name like "example.org", resolved via
     * .well-known, or a full homeserver URL) and finds out which login flows
     * it offers.
     */
    suspend fun discover(server: String): PendingLogin = withContext(Dispatchers.IO) {
        val dirs = newSessionDirs()
        try {
            val client = newBuilder(dirs.data.path, dirs.cache.path)
                .serverNameOrHomeserverUrl(server.trim())
                .build()
            val details = client.homeserverLoginDetails()
            val pending = PendingLogin(
                client = client,
                dataDir = dirs.data,
                cacheDir = dirs.cache,
                homeserver = details.url(),
                supportsPassword = details.supportsPasswordLogin(),
                supportsOauth = details.supportsOauthLogin(),
            )
            if (!pending.supportsPassword && !pending.supportsOauth) {
                throw UnsupportedLoginException(
                    "This server offers neither password nor OAuth login, so Nectar can't sign in to it.",
                )
            }
            pending
        } catch (t: Throwable) {
            dirs.delete()
            throw t
        }
    }

    /** Password login. On failure [pending] stays usable for another attempt. */
    suspend fun loginWithPassword(
        pending: PendingLogin,
        username: String,
        password: String,
    ): Client = withContext(Dispatchers.IO) {
        check(pending.supportsPassword) { "Server doesn't offer password login" }
        pending.client.login(
            username = username.trim(),
            password = password,
            initialDeviceName = DEVICE_NAME,
            deviceId = null,
        )
        persist(pending)
    }

    /**
     * Starts OAuth login and returns the authorization URL to open in a
     * browser. The browser redirects back to the app with a URL to pass to
     * [finishOauth].
     */
    suspend fun startOauth(pending: PendingLogin): String = withContext(Dispatchers.IO) {
        check(pending.supportsOauth) { "Server doesn't offer OAuth login" }
        pending.oauthData?.let { abortQuietly(pending, it) }
        val data = pending.client.urlForOauth(
            oauthConfiguration = oauthConfiguration,
            prompt = null,
            loginHint = null,
            deviceId = null,
            additionalScopes = null,
        )
        pending.oauthData = data
        data.loginUrl()
    }

    /** Completes OAuth login with the redirect URL the browser sent back. */
    suspend fun finishOauth(pending: PendingLogin, callbackUrl: String): Client = withContext(Dispatchers.IO) {
        val data = checkNotNull(pending.oauthData) { "No OAuth login in progress" }
        // A redirect from an earlier attempt (e.g. an old tab after "open browser
        // again") must not consume or abort the attempt that's in progress.
        if (stateOf(callbackUrl) != stateOf(data.loginUrl())) throw StaleOauthCallbackException()
        try {
            pending.client.loginWithOauthCallback(callbackUrl)
        } catch (e: OAuthException) {
            // The SDK has consumed (or rejected) this attempt; a retry starts afresh.
            pending.oauthData?.let { abortQuietly(pending, it) }
            pending.oauthData = null
            throw e
        }
        pending.oauthData = null
        persist(pending)
    }

    /** Cancels an OAuth attempt in progress, keeping [pending] usable. */
    suspend fun cancelOauth(pending: PendingLogin) = withContext(Dispatchers.IO) {
        pending.oauthData?.let { abortQuietly(pending, it) }
        pending.oauthData = null
    }

    /** Throws away a login that won't be finished, deleting its store. */
    suspend fun abandon(pending: PendingLogin) = withContext(Dispatchers.IO) {
        pending.oauthData?.let { abortQuietly(pending, it) }
        pending.oauthData = null
        pending.client.close()
        SessionDirs(pending.dataDir, pending.cacheDir).delete()
    }

    private fun persist(pending: PendingLogin): Client {
        sessionStore.save(StoredSession(pending.client.session(), pending.dataDir.path, pending.cacheDir.path))
        return pending.client
    }

    private fun stateOf(url: String): String? = Uri.parse(url).getQueryParameter("state")

    private suspend fun abortQuietly(pending: PendingLogin, data: OAuthAuthorizationData) {
        try {
            pending.client.abortOauthAuth(data)
        } catch (_: Exception) {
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
        // DISCOVER takes the stable MSC4186 flag if the server has it, else the
        // unstable `org.matrix.simplified_msc3575` one. Synapse (as of 1.14x)
        // and conduwuit only advertise the unstable flag, so DISCOVER_STABLE
        // refused them.
        slidingSync: SlidingSyncVersionBuilder = SlidingSyncVersionBuilder.DISCOVER,
    ): ClientBuilder =
        ClientBuilder()
            .sqliteStore(SqliteStoreBuilder(dataPath = dataPath, cachePath = cachePath))
            .slidingSyncVersionBuilder(slidingSync)
            .setSessionDelegate(sessionDelegate)
            // Encryption setup follows Element X (RustMatrixClientFactory): create
            // cross-signing and key storage for new accounts, fetch missing room
            // keys from key storage when a message fails to decrypt, decrypt
            // from any device (MSC4153 exclude-insecure is opt-in there too),
            // and share room history with people we invite (MSC3061-style).
            .autoEnableCrossSigning(true)
            .autoEnableBackups(true)
            .backupDownloadStrategy(BackupDownloadStrategy.AFTER_DECRYPTION_FAILURE)
            .roomKeyRecipientStrategy(CollectStrategy.ERROR_ON_VERIFIED_USER_PROBLEM)
            .decryptionSettings(DecryptionSettings(senderDeviceTrustRequirement = TrustRequirement.UNTRUSTED))
            .enableShareHistoryOnInvite(true)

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

    private data class SessionDirs(val data: File, val cache: File) {
        fun delete() {
            data.deleteRecursively()
            cache.deleteRecursively()
        }
    }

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
