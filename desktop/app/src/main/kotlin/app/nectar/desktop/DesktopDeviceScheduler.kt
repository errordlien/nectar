package app.nectar.desktop

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.scheduling.DeviceScheduler
import app.nectar.core.matrix.scheduling.PermanentSendException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Sends send-later messages the homeserver can't hold (no MSC4140 delayed
 * events). The desktop counterpart of Android's WorkManager jobs: timers that
 * run while Nectar is open, which includes sitting in the system tray. A
 * message that came due while Nectar was closed goes out the next time it
 * starts (MessageScheduler re-arms its queue on start-up).
 */
class DesktopDeviceScheduler(
    private val scope: CoroutineScope,
    private val sessions: StateFlow<MatrixSession?>,
) : DeviceScheduler {

    private val jobs = ConcurrentHashMap<String, Job>()

    override fun enqueue(id: String, sendAtMillis: Long) {
        jobs.remove(id)?.cancel()
        jobs[id] = launch(id, sendAtMillis)
    }

    override fun ensure(id: String, sendAtMillis: Long) {
        jobs.compute(id) { _, existing -> existing?.takeIf { it.isActive } ?: launch(id, sendAtMillis) }
    }

    override fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    private fun launch(id: String, sendAtMillis: Long): Job = scope.launch {
        delay((sendAtMillis - System.currentTimeMillis()).coerceAtLeast(0))
        var backoff = FIRST_RETRY_MS
        while (true) {
            val session = sessions.filterNotNull().first()
            try {
                session.scheduler.sendDue(id)
                break
            } catch (e: CancellationException) {
                throw e
            } catch (_: PermanentSendException) {
                // Stays on the Scheduled list with its error, to send or cancel by hand.
                break
            } catch (_: Exception) {
                // Offline or the server is down: keep trying, like WorkManager's backoff.
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
        jobs.remove(id, coroutineContext[Job])
    }

    private companion object {
        const val FIRST_RETRY_MS = 30_000L
        const val MAX_RETRY_MS = 30 * 60_000L
    }
}
