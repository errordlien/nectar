package app.nectar.calls.matrix

import android.content.Context
import android.content.Intent
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.calls.CallSignal
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The Matrix call this phone is in. */
data class ActiveCall(
    val roomId: String,
    val roomName: String,
    val joined: Boolean = false,
    val sharingScreen: Boolean = false,
)

/**
 * What the rest of the app knows about the in-app Matrix call. The call
 * itself lives in [MatrixCallActivity], which reports here; there's never
 * more than one.
 */
class MatrixCallController(
    private val scope: CoroutineScope,
    private val sessions: SessionController,
) {
    private val _current = MutableStateFlow<ActiveCall?>(null)
    val current: StateFlow<ActiveCall?> = _current.asStateFlow()

    /** Set by the call screen while a call is up. Main thread only. */
    internal var onHangUp: (() -> Unit)? = null

    internal fun update(call: ActiveCall?) {
        _current.value = call
    }

    fun hangUp() {
        onHangUp?.invoke()
    }

    /** Tells the caller and your other devices that you won't answer. */
    fun decline(ring: CallSignal): Job = scope.launch {
        // A push may have rung before the app finished starting.
        val session = withTimeoutOrNull(SESSION_WAIT_MS) { sessions.session.filterNotNull().first() } ?: return@launch
        if (session.userId != ring.accountId) return@launch
        try {
            session.matrixCalls.decline(ring)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // It stopped ringing here; the caller just sees it time out.
        }
    }

    companion object {
        /** Inside the time Android gives a broadcast receiver. */
        private const val SESSION_WAIT_MS = 8_000L

        /** Starts the call in [roomId], joins the one going on, or returns to it. */
        fun intent(context: Context, roomId: String, video: Boolean): Intent =
            Intent(context, MatrixCallActivity::class.java)
                .putExtra(MatrixCallActivity.EXTRA_ROOM_ID, roomId)
                .putExtra(MatrixCallActivity.EXTRA_VIDEO, video)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
