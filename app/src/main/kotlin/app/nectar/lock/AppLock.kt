package app.nectar.lock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long Nectar can be out of sight before it asks again. */
enum class LockAfter(val millis: Long, val label: String) {
    Immediately(0, "As soon as you leave Nectar"),
    OneMinute(60_000, "After 1 minute"),
    FiveMinutes(5 * 60_000, "After 5 minutes"),
    FifteenMinutes(15 * 60_000, "After 15 minutes"),
}

/** A screen of Nectar's that shows chats or accounts, so it hides behind the app lock. Call screens don't. */
interface LockableActivity

/**
 * Whether Nectar's screens are locked: from a cold start, and again once every
 * [LockableActivity] has been out of sight for [lockAfter]. It only hides the
 * screens. Sync, notifications and calls carry on behind it.
 *
 * Main thread only.
 */
class AppLock(
    private val enabled: () -> Boolean,
    private val lockAfter: () -> LockAfter,
    /** Milliseconds from a clock that only runs forward, also while the phone sleeps. */
    private val now: () -> Long,
) {
    private val _locked = MutableStateFlow(enabled())
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The lock screen should ask by itself, once. After a cancelled prompt it waits for its button. */
    private var promptDue = true

    /** Nobody is signed in, so there's nothing to hide (and signing in goes through the browser). */
    var signedOut = false
        set(value) {
            field = value
            if (value) unlock()
        }

    private var started = 0
    private var leftAt: Long? = null

    /** Nectar opened something that hands back a result: a photo picker, a permission page, Android's PIN screen. */
    private var awaitingResult = false

    fun onStarted() {
        if (started++ > 0) return
        val away = leftAt?.let { now() - it }
        leftAt = null
        if (_locked.value) {
            // Back from Android's own PIN screen without unlocking: don't throw it up again.
            if (!awaitingResult) promptDue = true
            return
        }
        if (away == null || signedOut || !enabled()) return
        val allowed = if (awaitingResult) maxOf(lockAfter().millis, RESULT_GRACE_MS) else lockAfter().millis
        if (away >= allowed) {
            promptDue = true
            _locked.value = true
        }
    }

    fun onResumed() {
        awaitingResult = false
    }

    fun onStopped(changingConfiguration: Boolean) {
        started--
        // Rotating stops and restarts the screen without leaving it.
        if (started == 0 && !changingConfiguration) leftAt = now()
    }

    fun onLaunchForResult() {
        awaitingResult = true
    }

    fun unlock() {
        _locked.value = false
    }

    /** True once each time the lock screen should ask without being tapped. */
    fun takePrompt(): Boolean = promptDue.also { promptDue = false }

    /** The prompt went away unanswered, e.g. because the screen rotated. */
    fun promptAgain() {
        promptDue = true
    }

    companion object {
        /** Long enough to pick a photo without unlocking again, short enough not to be a way round the lock. */
        const val RESULT_GRACE_MS = 2 * 60_000L
    }
}
