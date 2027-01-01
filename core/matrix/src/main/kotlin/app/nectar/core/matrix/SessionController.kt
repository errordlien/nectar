package app.nectar.core.matrix

import app.nectar.core.matrix.auth.HomeserverNotFoundException
import app.nectar.core.matrix.auth.IdentityProvider
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.scheduling.DeviceScheduler
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.OAuthException
import org.matrix.rustcomponents.sdk.SsoException
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.SyncServiceState
import org.matrix.rustcomponents.sdk.SyncServiceStateObserver
import org.matrix.rustcomponents.sdk.TaskHandle

/** Where the user is in the sign-in flow. */
sealed interface LoginStep {
    /** Asking which homeserver to use. */
    data object ChooseServer : LoginStep

    /** Server found; showing the login methods it offers. */
    data class ChooseMethod(
        val homeserver: String,
        val password: Boolean,
        val oauth: Boolean,
        /** Legacy Matrix single sign-on (no MAS). */
        val sso: Boolean = false,
        /** SSO providers to show as buttons; empty with [sso] means one generic button. */
        val identityProviders: List<IdentityProvider> = emptyList(),
    ) : LoginStep

    /**
     * OAuth or SSO page opened in the browser; waiting for it to redirect back.
     * [sso] and [idpId] say which, so "open browser again" restarts the same one.
     */
    data class AwaitingBrowser(
        val homeserver: String,
        val sso: Boolean = false,
        val idpId: String? = null,
    ) : LoginStep
}

sealed interface AppState {
    data object Loading : AppState
    data class LoggedOut(
        val step: LoginStep = LoginStep.ChooseServer,
        val busy: Boolean = false,
        val error: String? = null,
    ) : AppState
    data class LoggedIn(
        val userId: String,
        val homeserver: String,
        val syncState: SyncServiceState? = null,
        val signingOut: Boolean = false,
        /** Scheduled messages the server couldn't cancel; non-zero asks the user to confirm logout. */
        val unsentScheduledOnLogout: Int = 0,
    ) : AppState
}

/**
 * Owner of one account's Matrix client and its sync service. Lives in the
 * application object (not a ViewModel) so there's exactly one client per
 * account, whatever happens to activities. [app.nectar.core.matrix.accounts.Accounts]
 * holds one of these for each account.
 *
 * Discovery, login (password or OAuth), restore and logout run one at a time
 * under [mutex], so a logout can't interleave with sync start-up or with a
 * later login. A login in progress keeps its [PendingLogin] here, because the
 * OAuth redirect must be completed on the client that started it.
 */
class SessionController(
    private val sessionManager: MatrixSessionManager,
    private val scope: CoroutineScope,
    private val scheduledDir: File,
    private val deviceScheduler: DeviceScheduler,
    /** False for an account that's already signed in elsewhere in Nectar: two copies would fight over its messages. */
    private val mayUse: (userId: String) -> Boolean = { true },
) {
    private val _state = MutableStateFlow<AppState>(AppState.Loading)
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var client: Client? = null
    private var syncService: SyncService? = null
    private var syncStateHandle: TaskHandle? = null
    private var pending: PendingLogin? = null

    private val _browserRequests = Channel<String>(Channel.BUFFERED)

    /** Authorization URLs the UI should open in a browser (a Custom Tab on Android, the default browser on desktop). */
    val browserRequests: Flow<String> = _browserRequests.receiveAsFlow()

    private val _session = MutableStateFlow<MatrixSession?>(null)

    /** Chat list, conversations and media for the signed-in account; null while signed out or starting. */
    val session: StateFlow<MatrixSession?> = _session.asStateFlow()

    private val _push = MutableStateFlow<MatrixPush?>(null)

    /** Push (pusher registration, fetching pushed events) for the signed-in account. */
    val push: StateFlow<MatrixPush?> = _push.asStateFlow()

    /**
     * Waits for the stored session to be restored and sync to be set up, which
     * is what happens when a push starts the app from cold. Null if nobody is
     * signed in or start-up doesn't finish within [timeoutMillis].
     */
    suspend fun awaitPush(timeoutMillis: Long = 20_000): MatrixPush? = withTimeoutOrNull(timeoutMillis) {
        combine(_state, _push) { state, push ->
            when {
                push != null -> Ready(push)
                state is AppState.LoggedOut -> Ready(null)
                state is AppState.LoggedIn && state.syncState == SyncServiceState.ERROR -> Ready(null)
                else -> null
            }
        }.first { it != null }?.push
    }

    private class Ready(val push: MatrixPush?)

    init {
        scope.launch {
            mutex.withLock {
                val restored = runCatching { sessionManager.restore() }.getOrNull()
                if (restored != null) startSession(restored) else _state.value = AppState.LoggedOut()
            }
        }
    }

    /** Step 1: resolve the homeserver and find its login methods. */
    fun discover(server: String) {
        val current = loggedOutIdle() ?: return
        if (server.isBlank()) {
            _state.value = current.copy(error = "Enter your homeserver.")
            return
        }
        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            mutex.withLock {
                pending?.let { sessionManager.abandon(it) }
                pending = null
                runCatching { sessionManager.discover(server) }
                    .onSuccess {
                        pending = it
                        _state.value = AppState.LoggedOut(step = it.methodStep())
                    }
                    .onFailure { _state.value = AppState.LoggedOut(error = it.userMessage()) }
            }
        }
    }

    /** Back from choosing a method to choosing a server. */
    fun changeServer() {
        loggedOutIdle() ?: return
        _state.value = AppState.LoggedOut(busy = true)
        scope.launch {
            mutex.withLock {
                pending?.let { sessionManager.abandon(it) }
                pending = null
                _state.value = AppState.LoggedOut()
            }
        }
    }

    fun loginWithPassword(username: String, password: String) {
        val current = loggedOutIdle() ?: return
        if (current.step !is LoginStep.ChooseMethod) return
        if (username.isBlank() || password.isEmpty()) {
            _state.value = current.copy(error = "Username and password are both required.")
            return
        }
        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            mutex.withLock {
                val login = pending ?: return@withLock restartLogin()
                runCatching { sessionManager.loginWithPassword(login, username, password) }
                    .onSuccess { signedIn(it) }
                    .onFailure { _state.value = current.copy(busy = false, error = it.userMessage()) }
            }
        }
    }

    /**
     * Starts OAuth login: builds the authorization URL and asks the UI (via
     * [browserRequests]) to open it in a browser.
     */
    fun startOauth() {
        val current = loggedOutIdle() ?: return
        val homeserver = when (val step = current.step) {
            is LoginStep.ChooseMethod -> step.homeserver
            is LoginStep.AwaitingBrowser -> step.homeserver
            LoginStep.ChooseServer -> return
        }
        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            mutex.withLock {
                val login = pending ?: return@withLock restartLogin()
                runCatching { sessionManager.startOauth(login) }
                    .onSuccess { url ->
                        _state.value = AppState.LoggedOut(step = LoginStep.AwaitingBrowser(homeserver))
                        _browserRequests.send(url)
                    }
                    .onFailure {
                        _state.value = AppState.LoggedOut(step = login.methodStep(), error = it.userMessage())
                    }
            }
        }
    }

    /**
     * Starts legacy SSO, straight to identity provider [idpId] if given, and
     * asks the UI to open the server's SSO page.
     */
    fun startSso(idpId: String?) {
        val current = loggedOutIdle() ?: return
        val homeserver = when (val step = current.step) {
            is LoginStep.ChooseMethod -> step.homeserver
            is LoginStep.AwaitingBrowser -> step.homeserver
            LoginStep.ChooseServer -> return
        }
        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            mutex.withLock {
                val login = pending ?: return@withLock restartLogin()
                runCatching { sessionManager.startSso(login, idpId) }
                    .onSuccess { url ->
                        _state.value = AppState.LoggedOut(step = LoginStep.AwaitingBrowser(homeserver, sso = true, idpId = idpId))
                        _browserRequests.send(url)
                    }
                    .onFailure {
                        _state.value = AppState.LoggedOut(step = login.methodStep(), error = it.userMessage())
                    }
            }
        }
    }

    /** "Open browser again" while waiting: restarts whichever browser login was running. */
    fun reopenBrowser() {
        val step = (_state.value as? AppState.LoggedOut)?.step as? LoginStep.AwaitingBrowser ?: return
        if (step.sso) startSso(step.idpId) else startOauth()
    }

    /** The browser redirected back to the app with [callbackUrl] (OAuth or SSO). */
    fun onBrowserCallback(callbackUrl: String) {
        scope.launch {
            mutex.withLock {
                val current = _state.value as? AppState.LoggedOut ?: return@withLock
                val login = pending
                if (login == null || current.step !is LoginStep.AwaitingBrowser) {
                    // Usually the process was killed while the browser was open,
                    // which loses the in-memory login state the callback needs.
                    _state.value = current.copy(
                        busy = false,
                        error = "That sign-in didn't finish in time. Please try again.",
                    )
                    return@withLock
                }
                _state.value = current.copy(busy = true, error = null)
                runCatching {
                    if (current.step.sso) {
                        sessionManager.finishSso(login, callbackUrl)
                    } else {
                        sessionManager.finishOauth(login, callbackUrl)
                    }
                }
                    .onSuccess { signedIn(it) }
                    .onFailure {
                        _state.value = if (it is StaleOauthCallbackException) {
                            // Leftover tab from a replaced attempt: keep waiting for the current one.
                            current.copy(busy = false)
                        } else {
                            AppState.LoggedOut(step = login.methodStep(), error = it.userMessage())
                        }
                    }
            }
        }
    }

    /** User gave up on the browser step. */
    fun cancelOauth() {
        val current = loggedOutIdle() ?: return
        if (current.step !is LoginStep.AwaitingBrowser) return
        _state.value = current.copy(busy = true)
        scope.launch {
            mutex.withLock {
                val login = pending ?: return@withLock restartLogin()
                if (current.step.sso) sessionManager.cancelSso(login) else sessionManager.cancelOauth(login)
                _state.value = AppState.LoggedOut(step = login.methodStep())
            }
        }
    }

    /** The UI couldn't open a browser for the OAuth step. */
    fun onBrowserUnavailable() {
        val current = _state.value as? AppState.LoggedOut ?: return
        _state.value = current.copy(error = "No web browser is installed, which browser sign-in needs.")
    }

    private fun loggedOutIdle(): AppState.LoggedOut? =
        (_state.value as? AppState.LoggedOut)?.takeUnless { it.busy }

    /** Leaves the sign-in screen for good: throws away whatever sign-in was under way. */
    fun abandonLogin() {
        if (_state.value !is AppState.LoggedOut) return
        scope.launch {
            mutex.withLock {
                pending?.let { sessionManager.abandon(it) }
                pending = null
            }
        }
    }

    /** Called with [mutex] held, after a login (not a restore). */
    private suspend fun signedIn(client: Client) {
        pending = null
        val userId = client.userId()
        if (mayUse(userId)) return startSession(client)
        sessionManager.logout(client)
        _state.value = AppState.LoggedOut(error = "You're already signed in as $userId in Nectar. Sign in with a different account.")
    }

    /** Called with [mutex] held, when the pending login vanished unexpectedly. */
    private fun restartLogin() {
        _state.value = AppState.LoggedOut(error = "Sign-in was interrupted. Please start again.")
    }

    private fun PendingLogin.methodStep() =
        LoginStep.ChooseMethod(
            homeserver,
            password = supportsPassword,
            oauth = supportsOauth,
            sso = supportsSso,
            identityProviders = identityProviders,
        )

    private fun Throwable.userMessage(): String = when (this) {
        is OAuthException.Cancelled -> "Sign-in was cancelled."
        is OAuthException.NotSupported -> "This server doesn't support OAuth sign-in."
        is SsoException.CallbackUrlInvalid ->
            "The server sent the browser back without a login token. Please try again.\n\n$message"
        is SsoException.LoginWithTokenFailed ->
            "The server rejected the single sign-on login token. Please try again.\n\n$message"
        is HomeserverNotFoundException ->
            "$message\n\nIf your homeserver runs on another host (like matrix.example.com), " +
                "https://<your domain>/.well-known/matrix/client should return " +
                "{\"m.homeserver\": {\"base_url\": \"https://matrix.example.com\"}}. " +
                "You can also enter the homeserver address directly."
        else -> networkMessage(message ?: toString())
    }

    /**
     * The SDK reports any connection problem as "error sending request for url
     * (...)". Add the certificate reason when the TLS check refused it, or a
     * hint otherwise.
     */
    private fun networkMessage(raw: String): String {
        if (raw.contains("simplified_msc3575")) {
            return "This server doesn't offer simplified sliding sync, which Nectar needs. " +
                "Synapse 1.114 or newer has it on by default (unless " +
                "experimental_features: msc3575_enabled is false); conduwuit/continuwuity " +
                "have it too.\n\n$raw"
        }
        if (!raw.contains("error sending request", ignoreCase = true)) return raw
        TlsDiagnostics.explain(raw)?.let { tls ->
            return "Couldn't connect securely to ${tls.host}: ${tls.reason}." +
                (tls.detail?.let { "\n\n$it" } ?: "")
        }
        return "Couldn't reach the server. Check the address, and that this phone can open it " +
            "in a browser.\n\n$raw"
    }

/**
     * Signs out. First cancels scheduled messages held by the server; if some
     * can't be cancelled (offline, say) it stops and asks, unless [force].
     */
    fun logout(force: Boolean = false) {
        val current = _state.value
        if (current !is AppState.LoggedIn || current.signingOut) return
        _state.value = current.copy(signingOut = true, unsentScheduledOnLogout = 0)
        scope.launch {
            mutex.withLock {
                val active = client ?: return@withLock
                val scheduler = _session.value?.scheduler
                if (scheduler != null) {
                    val stuck = runCatching { scheduler.cancelAllForLogout() }.getOrDefault(0)
                    if (stuck > 0 && !force) {
                        scheduler.resume()
                        _state.update { s ->
                            if (s is AppState.LoggedIn) s.copy(signingOut = false, unsentScheduledOnLogout = stuck) else s
                        }
                        return@withLock
                    }
                }
                runCatching { scheduler?.forget() }
                client = null
                stopSync()
                sessionManager.logout(active)
                _state.value = AppState.LoggedOut()
            }
        }
    }

    fun dismissLogoutWarning() {
        _state.update { s -> if (s is AppState.LoggedIn) s.copy(unsentScheduledOnLogout = 0) else s }
    }

    /** Called with [mutex] held. */
    private suspend fun startSession(client: Client) {
        this.client = client
        _state.value = AppState.LoggedIn(userId = client.userId(), homeserver = client.homeserver())
        try {
            // Offline mode makes the service retry by itself once the network is
            // back, instead of stopping in ERROR and needing a manual restart.
            val service = client.syncService().withOfflineMode().finish()
            syncService = service
            _push.value = MatrixPush(client, service)
            syncStateHandle = service.state(object : SyncServiceStateObserver {
                override fun onUpdate(state: SyncServiceState) {
                    _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = state) else s }
                }
            })
            _session.value = MatrixSession.start(client, service, scheduledDir, deviceScheduler, sessionManager.searchIndexFiles(), sessionManager.storageEncrypted(), sessionManager.profilesFile(), sessionManager.swarmFiles())
        } catch (e: Exception) {
            _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = SyncServiceState.ERROR) else s }
        }
    }

    /** Called with [mutex] held. */
    private suspend fun stopSync() {
        _push.value?.close()
        _push.value = null
        _session.value?.close()
        _session.value = null
        syncStateHandle?.cancel()
        syncStateHandle = null
        try {
            syncService?.stop()
        } catch (_: Exception) {
        }
        syncService = null
    }
}
