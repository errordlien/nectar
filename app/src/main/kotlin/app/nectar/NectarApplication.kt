package app.nectar

import android.app.Application
import app.nectar.core.matrix.MatrixSessionManager

class NectarApplication : Application() {
    // Manual DI for now; swap for Metro/Hilt once there's more than one graph node.
    val sessionManager by lazy { MatrixSessionManager(this) }
}
