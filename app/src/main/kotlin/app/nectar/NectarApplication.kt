package app.nectar

import android.app.Application
import android.content.pm.ApplicationInfo
import app.nectar.calls.CallNotifier
import app.nectar.calls.CallRedirector
import app.nectar.calls.ContactsCallBack
import app.nectar.core.matrix.MatrixPlatform
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.scheduling.WorkDeviceScheduler
import java.io.File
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

    /** On-device fallback for send-later (WorkManager + exact alarms). */
    lateinit var deviceScheduler: WorkDeviceScheduler
        private set

    /** Call redirect: rings for bridged and Matrix calls, and hands them off. */
    lateinit var callNotifier: CallNotifier
        private set
    val callRedirector = CallRedirector(
        // A bridged caller merged with a Matrix account can be called back there.
        matrixCallBack = ContactsCallBack {
            if (::sessionController.isInitialized) sessionController.session.value?.contacts?.state?.value else null
        },
    )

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
        deviceScheduler = WorkDeviceScheduler(this)
        sessionController = SessionController(
            sessionManager = MatrixSessionManager(this, OAuthClient.configuration),
            scope = appScope,
            scheduledDir = File(filesDir, "scheduled"),
            deviceScheduler = deviceScheduler,
        )
        callNotifier = CallNotifier(this, appScope)
        appScope.launch {
            sessionController.session.collectLatest { session ->
                // Sign-out or a new account: nothing of the old one may keep ringing.
                callNotifier.reset()
                session?.calls?.signals?.collect { callNotifier.onSignal(it) }
            }
        }
    }
}
