package app.nectar

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.scheduling.DeviceScheduler
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.SyncServiceState
import org.matrix.rustcomponents.sdk.SyncServiceStateObserver
import org.matrix.rustcomponents.sdk.TaskHandle

sealed interface AppState {
    data object Loading : AppState
    data class LoggedOut(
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
 * Process-wide owner of the active Matrix client and its sync service. Lives in
 * [NectarApplication] (not a ViewModel) so there's exactly one client per
 * process, whatever happens to activities.
 *
 * Login, restore and logout run one at a time under [mutex], so a logout can't
 * interleave with sync start-up or with a later login.
 */
class SessionController(
    private val sessionManager: MatrixSessionManager,
    private val scope: CoroutineScope,
    private val scheduledDir: File,
    private val deviceScheduler: DeviceScheduler,
) {
    private val _state = MutableStateFlow<AppState>(AppState.Loading)
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var client: Client? = null
    private var syncService: SyncService? = null
    private var syncStateHandle: TaskHandle? = null

    private val _session = MutableStateFlow<MatrixSession?>(null)

    /** Chat list, conversations and media for the signed-in account; null while signed out or starting. */
    val session: StateFlow<MatrixSession?> = _session.asStateFlow()

    init {
        scope.launch {
            mutex.withLock {
                val restored = runCatching { sessionManager.restore() }.getOrNull()
                if (restored != null) startSession(restored) else _state.value = AppState.LoggedOut()
            }
        }
    }

    fun login(server: String, username: String, password: String) {
        val current = _state.value
        if (current !is AppState.LoggedOut || current.busy) return
        if (server.isBlank() || username.isBlank() || password.isEmpty()) {
            _state.value = AppState.LoggedOut(error = "Server, username and password are all required.")
            return
        }
        _state.value = AppState.LoggedOut(busy = true)
        scope.launch {
            mutex.withLock {
                runCatching { sessionManager.loginWithPassword(server, username, password) }
                    .onSuccess { startSession(it) }
                    .onFailure { _state.value = AppState.LoggedOut(error = it.message ?: it.toString()) }
            }
        }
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
            syncStateHandle = service.state(object : SyncServiceStateObserver {
                override fun onUpdate(state: SyncServiceState) {
                    _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = state) else s }
                }
            })
            service.start()
            _session.value = MatrixSession.start(client, service, scheduledDir, deviceScheduler)
        } catch (e: Exception) {
            _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = SyncServiceState.ERROR) else s }
        }
    }

    /** Called with [mutex] held. */
    private suspend fun stopSync() {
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
