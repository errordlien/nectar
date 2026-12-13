package app.nectar

import android.app.Application
import android.content.pm.ApplicationInfo
import app.nectar.core.matrix.MatrixPlatform
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.scheduling.WorkDeviceScheduler
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class NectarApplication : Application() {

    /** Lives as long as the process; owns work that must outlive any screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Manual DI for now; swap for Metro/Hilt once there's more than one graph node.
    lateinit var sessionController: SessionController
        private set

    /** On-device fallback for send-later (WorkManager + exact alarms). */
    lateinit var deviceScheduler: WorkDeviceScheduler
        private set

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
    }
}
