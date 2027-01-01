package app.nectar.core.matrix

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.nectar.core.matrix.auth.DiscoveryAttempt
import app.nectar.core.matrix.auth.HomeserverDiscovery
import app.nectar.core.matrix.auth.HomeserverNotFoundException
import app.nectar.core.matrix.auth.IdentityProvider
import app.nectar.core.matrix.search.SearchIndexFiles
import app.nectar.core.matrix.swarm.SwarmFiles
import kotlinx.coroutines.CancellationException
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuildException
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientSessionDelegate
import org.matrix.rustcomponents.sdk.OAuthConfiguration
import org.matrix.rustcomponents.sdk.OAuthException
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.SsoHandler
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
 * [MatrixSessionManager.discover]; finish it with password, OAuth or SSO login, or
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
    internal val storeKey: String,
    /** The resolved homeserver URL, for display. */
    val homeserver: String,
    val supportsPassword: Boolean,
    val supportsOauth: Boolean,
    /**
     * Legacy Matrix SSO (`m.login.sso`, e.g. Synapse `oidc_providers`, SAML or
     * CAS) without Matrix Authentication Service. False when [supportsOauth],
     * because MAS also advertises a compatibility SSO flow and OAuth is better.
     */
    val supportsSso: Boolean,
    /** Providers to offer as buttons; empty means one generic SSO button. */
    val identityProviders: List<IdentityProvider>,
) {
    internal var oauthData: OAuthAuthorizationData? = null
    internal var ssoHandler: SsoHandler? = null
}

/**
 * Owns the lifecycle of the matrix-rust-sdk [Client]: homeserver discovery,
 * password and OAuth (Matrix Authentication Service) login, restoring a stored
 * session on launch, and logout.
 *
 * One of these per account. Each login gets its own store directory, so several
 * clients can run side by side.
 */
class MatrixSessionManager(
    /** Parent of each session's persistent store (Android: filesDir). */
    private val filesDir: File,
    /** Parent of each session's cache store (Android: cacheDir). */
    private val cacheDir: File,
    private val oauthConfiguration: OAuthConfiguration,
    /** Where the homeserver sends the browser back after legacy SSO (an app-scheme URI). */
    private val ssoRedirectUri: String,
    private val sessionStore: SessionStore,
    /** Shown in the user's session list, e.g. "Nectar Android". */
    private val deviceName: String,
    /**
     * Keep the message search index on disk. Off on Windows: the SDK names its
     * folders after room ids, whose ":" Windows doesn't allow. The index then
     * lives in memory and is rebuilt from the message store at each launch.
     */
    private val searchIndexOnDisk: Boolean = true,
) {

    /** The signed-in account's search index files; null when signed out. */
    suspend fun searchIndexFiles(): SearchIndexFiles? = withContext(Dispatchers.IO) {
        sessionStore.load()?.let { SearchIndexFiles(File(it.dataPath, "search-indexed"), persistent = searchIndexOnDisk) }
    }

    /** Where the signed-in account's profiles keep what this device remembers; null when signed out. */
    suspend fun profilesFile(): File? = withContext(Dispatchers.IO) {
        sessionStore.load()?.let { File(it.dataPath, "profiles.json") }
    }

    /** Where the signed-in account's search of Swarm keeps its key and copies; null when signed out. */
    suspend fun swarmFiles(): SwarmFiles? = withContext(Dispatchers.IO) {
        sessionStore.load()?.let { stored ->
            SwarmFiles(
                folder = File(stored.cachePath, "swarm"),
                loadKeys = { withContext(Dispatchers.IO) { sessionStore.load()?.swarmKeys } },
                saveKeys = { keys ->
                    withContext(Dispatchers.IO) {
                        // Not for an account that has signed in meanwhile.
                        changeStored { if (it.dataPath == stored.dataPath) it.copy(swarmKeys = keys) else it }
                    }
                },
            )
        }
    }

    /** One change at a time, so that a new access token and another change can't undo each other. */
    private fun changeStored(change: (StoredSession) -> StoredSession) = synchronized(sessionStore) {
        val current = sessionStore.load() ?: return@synchronized
        sessionStore.save(change(current))
    }

    /** Whether the signed-in account's messages and keys are encrypted on this device. */
    suspend fun storageEncrypted(): Boolean = withContext(Dispatchers.IO) {
        sessionStore.load()?.storeKey != null
    }

    /** Restores the last session, or returns null if there isn't one. */
    suspend fun restore(): Client? = withContext(Dispatchers.IO) {
        val stored = sessionStore.load() ?: return@withContext null
        // Use the stored sliding sync version rather than discovering it, so
        // restoring doesn't need the network and works offline.
        val client = newBuilder(stored.dataPath, stored.cachePath, stored.storeKey, stored.session.slidingSyncVersion.toBuilder())
            .homeserverUrl(stored.session.homeserverUrl)
            .build()
        client.restoreSession(stored.session)
        client
    }

    /**
     * Resolves [server] (a server name like "example.org", a full Matrix ID,
     * or a homeserver URL) and finds out which login flows it offers.
     *
     * First the SDK's own discovery (`.well-known/matrix/client`, falling back
     * to treating the input as the homeserver URL), as Element X does. If that
     * fails, Nectar reads the well-known file itself, more leniently, and tries
     * its `base_url` and `https://matrix.<host>`. If nothing works, the
     * [HomeserverNotFoundException] lists what every attempt returned.
     */
    suspend fun discover(server: String): PendingLogin = withContext(Dispatchers.IO) {
        val input = HomeserverDiscovery.normalizeInput(server)
        val attempts = mutableListOf<DiscoveryAttempt>()
        tryServer(input, attempts)?.let { return@withContext it }

        val wellKnown = HomeserverDiscovery.fetchWellKnown(input)
        val baseUrl = (wellKnown as? HomeserverDiscovery.WellKnown.Found)?.baseUrl
        attempts += DiscoveryAttempt(
            HomeserverDiscovery.wellKnownUrl(input),
            when (wellKnown) {
                is HomeserverDiscovery.WellKnown.Found -> "points to ${wellKnown.baseUrl}"
                is HomeserverDiscovery.WellKnown.Problem -> wellKnown.description
            },
        )
        for (candidate in HomeserverDiscovery.fallbackCandidates(input, baseUrl)) {
            tryServer(candidate, attempts)?.let { return@withContext it }
        }
        throw HomeserverNotFoundException(input, attempts)
    }

    /**
     * Builds a client for [target] and reads its login details. Returns null
     * (recording why in [attempts]) if [target] isn't a reachable homeserver.
     * Throws when it found a homeserver that Nectar can't use, since trying
     * other addresses wouldn't help.
     */
    private suspend fun tryServer(target: String, attempts: MutableList<DiscoveryAttempt>): PendingLogin? {
        val dirs = newSessionDirs()
        val client = try {
            newBuilder(dirs.data.path, dirs.cache.path, dirs.storeKey)
                .serverNameOrHomeserverUrl(target)
                .build()
        } catch (e: CancellationException) {
            dirs.delete()
            throw e
        } catch (e: ClientBuildException) {
            dirs.delete()
            // Found a homeserver, but it lacks sliding sync: report that as is.
            if (e is ClientBuildException.SlidingSyncVersion || e is ClientBuildException.SlidingSync) throw e
            attempts += DiscoveryAttempt(target, e.short())
            return null
        } catch (e: Exception) {
            dirs.delete()
            attempts += DiscoveryAttempt(target, e.short())
            return null
        }
        try {
            val details = client.homeserverLoginDetails()
            val url = details.url()
            val oauth = details.supportsOauthLogin()
            val flows = HomeserverDiscovery.loginFlows(url)
            val sso = !oauth && (details.supportsSsoLogin() || flows?.sso == true)
            val pending = PendingLogin(
                client = client,
                dataDir = dirs.data,
                cacheDir = dirs.cache,
                storeKey = dirs.storeKey,
                homeserver = url,
                supportsPassword = details.supportsPasswordLogin(),
                supportsOauth = oauth,
                supportsSso = sso,
                identityProviders = if (sso) flows?.identityProviders.orEmpty() else emptyList(),
            )
            if (!pending.supportsPassword && !pending.supportsOauth && !pending.supportsSso) {
                throw UnsupportedLoginException(
                    "$url offers no login method Nectar supports (password, OAuth or single sign-on).",
                )
            }
            return pending
        } catch (t: Throwable) {
            client.close()
            dirs.delete()
            throw t
        }
    }

    private fun Throwable.short(): String =
        (message ?: javaClass.simpleName).lineSequence().first().take(240)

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
            initialDeviceName = deviceName,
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

    /**
     * Starts legacy SSO login (optionally straight to identity provider
     * [idpId]) and returns the URL to open in a browser. The homeserver
     * redirects back to [ssoRedirectUri] with a login token; pass that URL to
     * [finishSso].
     */
    suspend fun startSso(pending: PendingLogin, idpId: String?): String = withContext(Dispatchers.IO) {
        check(pending.supportsSso) { "Server doesn't offer single sign-on" }
        pending.ssoHandler?.close()
        val handler = pending.client.startSsoLogin(redirectUrl = ssoRedirectUri, idpId = idpId)
        pending.ssoHandler = handler
        handler.url()
    }

    /** Completes SSO login with the redirect URL (carrying `loginToken`) the browser sent back. */
    suspend fun finishSso(pending: PendingLogin, callbackUrl: String): Client = withContext(Dispatchers.IO) {
        val handler = checkNotNull(pending.ssoHandler) { "No single sign-on in progress" }
        handler.finish(callbackUrl)
        handler.close()
        pending.ssoHandler = null
        persist(pending)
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

    /** Forgets an SSO attempt in progress, keeping [pending] usable. */
    fun cancelSso(pending: PendingLogin) {
        pending.ssoHandler?.close()
        pending.ssoHandler = null
    }

    /** Throws away a login that won't be finished, deleting its store. */
    suspend fun abandon(pending: PendingLogin) = withContext(Dispatchers.IO) {
        cancelSso(pending)
        pending.oauthData?.let { abortQuietly(pending, it) }
        pending.oauthData = null
        pending.client.close()
        SessionDirs(pending.dataDir, pending.cacheDir, pending.storeKey).delete()
    }

    private fun persist(pending: PendingLogin): Client {
        sessionStore.save(StoredSession(pending.client.session(), pending.dataDir.path, pending.cacheDir.path, pending.storeKey))
        return pending.client
    }

    private fun stateOf(url: String): String? = queryParameter(url, "state")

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
        storeKey: String?,
        // DISCOVER takes the stable MSC4186 flag if the server has it, else the
        // unstable `org.matrix.simplified_msc3575` one. Synapse (as of 1.14x)
        // and conduwuit only advertise the unstable flag, so DISCOVER_STABLE
        // refused them.
        slidingSync: SlidingSyncVersionBuilder = SlidingSyncVersionBuilder.DISCOVER,
    ): ClientBuilder =
        ClientBuilder()
            .sqliteStore(SqliteStoreBuilder(dataPath = dataPath, cachePath = cachePath).key(storeKey?.let(Base64.getDecoder()::decode)))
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
            // Lets the search index fetch older messages (MessageSearch.startIndexing).
            .enableAutomaticBackPagination(true)
            // Holds the same text as the message store, so it gets the same key.
            // In dataPath because Android may delete single files from the cache
            // folder, which would corrupt the index.
            .run { if (searchIndexOnDisk) withSearchIndexStore(File(dataPath, "search").path, storeKey) else this }

    /** Keeps the stored session current when the SDK refreshes tokens. */
    private val sessionDelegate = object : ClientSessionDelegate {
        override fun retrieveSessionFromKeychain(userId: String): Session =
            sessionStore.load()?.session?.takeIf { it.userId == userId }
                ?: error("No stored session for $userId")

        override fun saveSessionInKeychain(session: Session) {
            changeStored { it.copy(session = session) }
        }
    }

    private fun SlidingSyncVersion.toBuilder(): SlidingSyncVersionBuilder = when (this) {
        SlidingSyncVersion.NONE -> SlidingSyncVersionBuilder.NONE
        SlidingSyncVersion.UNSTABLE -> SlidingSyncVersionBuilder.UNSTABLE
        SlidingSyncVersion.STABLE -> SlidingSyncVersionBuilder.STABLE
    }

    private data class SessionDirs(val data: File, val cache: File, val storeKey: String) {
        fun delete() {
            data.deleteRecursively()
            cache.deleteRecursively()
        }
    }

    private fun newSessionDirs(): SessionDirs {
        val id = UUID.randomUUID().toString()
        val data = File(filesDir, "sessions/$id").apply { mkdirs() }
        val cache = File(cacheDir, "sessions/$id").apply { mkdirs() }
        return SessionDirs(data, cache, newStoreKey())
    }

    internal companion object {
        /** A random key for one sign-in's stores. Only the encrypted [SessionStore] keeps it. */
        fun newStoreKey(): String =
            Base64.getEncoder().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

        /** First value of query parameter [name] in [url], decoded; null if absent or unparseable. */
        fun queryParameter(url: String, name: String): String? {
            val query = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
            return query.split('&').firstNotNullOfOrNull { pair ->
                val key = pair.substringBefore('=')
                if (URLDecoder.decode(key, "UTF-8") != name) return@firstNotNullOfOrNull null
                URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            }
        }
    }
}
