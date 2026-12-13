package app.nectar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nectar.core.matrix.MatrixSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    ) : AppState
}

class AppViewModel(private val sessionManager: MatrixSessionManager) : ViewModel() {

    private val _state = MutableStateFlow<AppState>(AppState.Loading)
    val state: StateFlow<AppState> = _state.asStateFlow()

    private var client: Client? = null
    private var syncService: SyncService? = null
    private var syncStateHandle: TaskHandle? = null

    init {
        viewModelScope.launch {
            val restored = runCatching { sessionManager.restore() }.getOrNull()
            if (restored != null) onLoggedIn(restored) else _state.value = AppState.LoggedOut()
        }
    }

    fun login(server: String, username: String, password: String) {
        if (server.isBlank() || username.isBlank() || password.isEmpty()) {
            _state.value = AppState.LoggedOut(error = "Server, username and password are all required.")
            return
        }
        _state.value = AppState.LoggedOut(busy = true)
        viewModelScope.launch {
            runCatching { sessionManager.loginWithPassword(server, username, password) }
                .onSuccess { onLoggedIn(it) }
                .onFailure { _state.value = AppState.LoggedOut(error = it.message ?: it.toString()) }
        }
    }

    fun logout() {
        val current = client ?: return
        viewModelScope.launch {
            stopSync()
            sessionManager.logout(current)
            client = null
            _state.value = AppState.LoggedOut()
        }
    }

    private suspend fun onLoggedIn(client: Client) {
        this.client = client
        _state.value = AppState.LoggedIn(userId = client.userId(), homeserver = client.homeserver())
        runCatching {
            val service = client.syncService().finish()
            syncService = service
            syncStateHandle = service.state(object : SyncServiceStateObserver {
                override fun onUpdate(state: SyncServiceState) {
                    _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = state) else s }
                }
            })
            service.start()
        }.onFailure {
            _state.update { s -> if (s is AppState.LoggedIn) s.copy(syncState = SyncServiceState.ERROR) else s }
        }
    }

    private suspend fun stopSync() {
        syncStateHandle?.cancel()
        syncStateHandle = null
        try {
            syncService?.stop()
        } catch (_: Exception) {
        }
        syncService = null
    }

    override fun onCleared() {
        syncStateHandle?.cancel()
        super.onCleared()
    }
}
