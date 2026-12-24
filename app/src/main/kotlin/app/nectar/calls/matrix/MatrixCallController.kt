package app.nectar.calls.matrix

import android.content.Context
import android.content.Intent
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.CallSignal
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The Matrix call this phone is in. */
data class ActiveCall(
    val chat: ChatKey,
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
    private val accounts: Accounts,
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
        val session = accounts.awaitSession(ring.accountId, SESSION_WAIT_MS) ?: return@launch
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

        /** Starts the call in [chat], joins the one going on, or returns to it. */
        fun intent(context: Context, chat: ChatKey, video: Boolean): Intent =
            Intent(context, MatrixCallActivity::class.java)
                .putExtra(MatrixCallActivity.EXTRA_CHAT, chat.tag)
                .putExtra(MatrixCallActivity.EXTRA_VIDEO, video)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
