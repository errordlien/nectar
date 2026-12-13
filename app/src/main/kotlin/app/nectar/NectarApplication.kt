package app.nectar

import android.app.Application
import android.content.pm.ApplicationInfo
import app.nectar.calls.CallNotifier
import app.nectar.calls.CallRedirector
import app.nectar.core.matrix.MatrixPlatform
import app.nectar.core.matrix.MatrixSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

class NectarApplication : Application() {

    /** Lives as long as the process; owns work that must outlive any screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Manual DI for now; swap for Metro/Hilt once there's more than one graph node.
    lateinit var sessionController: SessionController
        private set

    /** Call redirect: rings for bridged and Matrix calls, and hands them off. */
    lateinit var callNotifier: CallNotifier
        private set
    val callRedirector = CallRedirector()

    private val _roomRequests = Channel<String>(Channel.CONFLATED)

    /** Rooms something outside the UI (e.g. the call screen) wants opened. */
    val roomRequests: Flow<String> = _roomRequests.receiveAsFlow()

    fun requestOpenRoom(roomId: String) {
        _roomRequests.trySend(roomId)
    }

    override fun onCreate() {
        super.onCreate()
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        MatrixPlatform.init(this, debug = debuggable)
        sessionController = SessionController(MatrixSessionManager(this, OAuthClient.configuration), appScope)
        callNotifier = CallNotifier(this, appScope)
        appScope.launch {
            sessionController.session.collectLatest { session ->
                session?.calls?.signals?.collect { callNotifier.onSignal(it) }
            }
        }
    }
}
