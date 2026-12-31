package app.nectar.core.matrix.security

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.SessionVerificationController
import org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate
import org.matrix.rustcomponents.sdk.SessionVerificationData
import org.matrix.rustcomponents.sdk.SessionVerificationRequestDetails

/** One emoji of a short authentication string, e.g. 🐶 "Dog". */
data class SasEmoji(val symbol: String, val description: String)

/** Who is being verified. */
sealed interface VerificationTarget {
    /** This device, against another of the user's own devices. */
    data object ThisDevice : VerificationTarget

    /** Another person (their identity), like comparing safety numbers. */
    data class User(val userId: String) : VerificationTarget
}

sealed interface VerificationStep {
    data object Idle : VerificationStep

    /** We asked; waiting for the other device or person to accept. */
    data class Requesting(val target: VerificationTarget) : VerificationStep

    /** Another device (or person) asked to verify with us. */
    data class Incoming(
        val fromUserId: String,
        val fromName: String?,
        val deviceId: String,
        val deviceName: String?,
        val firstSeenMillis: Long,
    ) : VerificationStep

    /** Accepted; waiting for emojis to be exchanged. */
    data object Starting : VerificationStep

    /** Compare these with the other screen. */
    data class Compare(val emojis: List<SasEmoji>, val decimals: List<Int>) : VerificationStep

    /** Confirmed on our side; waiting for the other side to confirm. */
    data object Confirming : VerificationStep

    data object Done : VerificationStep
    data class Cancelled(val reason: String?) : VerificationStep
    data object Failed : VerificationStep
}

/**
 * Wraps the SDK's [SessionVerificationController] as a single state machine
 * the UI can render. Handles both directions: requests we start (verify this
 * device from another one, or verify a contact) and requests that arrive
 * (another of the user's devices asks to verify this one).
 */
class VerificationFlow internal constructor(
    private val client: Client,
    private val scope: CoroutineScope,
    /** Pushes to the person's phones, so they hear a request while Nectar is closed there. True if one was reached. */
    private val wakePhones: suspend () -> Boolean,
) : AutoCloseable {

    private val _step = MutableStateFlow<VerificationStep>(VerificationStep.Idle)
    val step: StateFlow<VerificationStep> = _step.asStateFlow()

    private val _phoneNotified = MutableStateFlow(false)

    /** Whether the current request to verify this device was pushed to a phone. */
    val phoneNotified: StateFlow<Boolean> = _phoneNotified.asStateFlow()

    /** Counts requests to verify this device, to tell whether one is still the latest. */
    private val requests = AtomicInteger()

    /** An incoming request the other device just took back, usually to ask again. */
    @Volatile private var withdrawn: VerificationStep.Incoming? = null

    /** "Start" was pressed for [withdrawn], so it goes for the request that replaces it. */
    @Volatile private var acceptNext = false

    private val mutex = Mutex()
    private var controller: SessionVerificationController? = null
    private var outgoing = false

    /** Between [askAgain] withdrawing a request and sending the next one. */
    @Volatile private var askingAgain = false

    private val delegate = object : SessionVerificationControllerDelegate {
        override fun didReceiveVerificationRequest(details: SessionVerificationRequestDetails) {
            // Ignore a second request while one is on screen.
            val current = _step.value
            val replaced = withdrawn?.takeIf {
                it.fromUserId == details.senderProfile.userId && it.deviceId == details.deviceId
            }
            if (replaced == null && current !is VerificationStep.Idle && current !is VerificationStep.Done &&
                current !is VerificationStep.Cancelled && current !is VerificationStep.Failed
            ) {
                return
            }
            outgoing = false
            val accepted = replaced != null && acceptNext
            withdrawn = null
            acceptNext = false
            scope.launch {
                runCatching {
                    controller?.acknowledgeVerificationRequest(details.senderProfile.userId, details.flowId)
                }
                if (accepted) return@launch accept()
                _step.value = VerificationStep.Incoming(
                    fromUserId = details.senderProfile.userId,
                    fromName = details.senderProfile.displayName,
                    deviceId = details.deviceId,
                    deviceName = details.deviceDisplayName,
                    firstSeenMillis = details.firstSeenTimestamp.toLong(),
                )
            }
        }

        override fun didAcceptVerificationRequest() {
            _step.value = VerificationStep.Starting
            // The side that asked starts the emoji exchange once the other accepts.
            if (outgoing) scope.launch { guard { it.startSasVerification() } }
        }

        override fun didStartSasVerification() {
            _step.value = VerificationStep.Starting
        }

        override fun didReceiveVerificationData(data: SessionVerificationData) {
            _step.value = when (data) {
                is SessionVerificationData.Emojis -> VerificationStep.Compare(
                    emojis = data.emojis.map { e -> SasEmoji(e.symbol(), e.description()).also { e.destroy() } },
                    decimals = emptyList(),
                )
                is SessionVerificationData.Decimals -> VerificationStep.Compare(
                    emojis = emptyList(),
                    decimals = data.values.map { it.toInt() },
                )
            }
        }

        override fun didFail() {
            _step.value = VerificationStep.Failed
        }

        override fun didCancel() {
            // Our own withdrawal: the next request is about to go out.
            if (askingAgain && _step.value is VerificationStep.Requesting) return
            val info = controller?.let { c -> c.sasCancelInfo() ?: c.requestCancelInfo() }
            val cancelled = VerificationStep.Cancelled(info?.takeUnless { it.cancelledByUs }?.reason)
            val asked = _step.value as? VerificationStep.Incoming
            if (asked == null) {
                _step.value = cancelled
                return
            }
            // A device that gets no answer takes its request back and sends a new one
            // ([askAgain]). Don't take the question away from someone about to answer it.
            withdrawn = asked
            scope.launch {
                delay(REPLACED_WITHIN_MS)
                if (withdrawn !== asked) return@launch
                withdrawn = null
                val waiting = _step.value === asked || (acceptNext && _step.value is VerificationStep.Starting)
                acceptNext = false
                if (waiting) _step.value = cancelled
            }
        }

        override fun didFinish() {
            _step.value = VerificationStep.Done
        }
    }

    /**
     * Fetches the controller so incoming requests are heard. The SDK drops
     * requests that arrive before this, so call it before syncing. It fails
     * while the account's identity isn't on this device yet (a new sign-in);
     * safe to call again.
     */
    internal suspend fun attach(): SessionVerificationController? = mutex.withLock {
        controller ?: try {
            client.getSessionVerificationController().also {
                it.setDelegate(delegate)
                controller = it
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Ask another of the user's own devices to verify this one. */
    fun verifyThisDevice() = verifyThisDevice(again = false)

    private fun verifyThisDevice(again: Boolean) {
        val number = requests.incrementAndGet()
        if (!again) _phoneNotified.value = false
        request(VerificationTarget.ThisDevice) { it.requestDeviceVerification() }
        scope.launch {
            if (!wakePhones() || requests.get() != number) return@launch
            _phoneNotified.value = true
            if (again) return@launch
            // The phone may have woken to this device and its request at once, and
            // ignored the request (see [askAgain]). By now it knows this device.
            delay(PHONE_WAKES_WITHIN_MS)
            if (requests.get() == number && _step.value == VerificationStep.Requesting(VerificationTarget.ThisDevice)) askAgain()
        }
    }

    /** Ask [userId] to verify identities with us (emoji comparison). */
    fun verifyUser(userId: String) = request(VerificationTarget.User(userId)) { it.requestUserVerification(userId) }

    private fun request(target: VerificationTarget, call: suspend (SessionVerificationController) -> Unit) {
        outgoing = true
        _step.value = VerificationStep.Requesting(target)
        scope.launch { guard(call) }
    }

    /**
     * Withdraws a request nobody has answered and sends a new one. A phone
     * whose app was paused when this device signed in drops the first request:
     * it arrives together with the news that this device exists, and the SDK
     * ignores requests from devices it doesn't know.
     */
    fun askAgain() {
        val asked = _step.value as? VerificationStep.Requesting ?: return
        if (askingAgain) return
        askingAgain = true
        scope.launch {
            try {
                runCatching { attach()?.cancelVerification() }
                // Lets the other device clear the old request before the new one arrives.
                delay(ASK_AGAIN_DELAY_MS)
            } finally {
                askingAgain = false
            }
            if (_step.value != asked) return@launch
            when (val target = asked.target) {
                VerificationTarget.ThisDevice -> verifyThisDevice(again = true)
                is VerificationTarget.User -> verifyUser(target.userId)
            }
        }
    }

    /** Accept an [VerificationStep.Incoming] request. The other side starts the emoji exchange. */
    fun accept() {
        _step.value = VerificationStep.Starting
        if (withdrawn != null) {
            acceptNext = true
            return
        }
        scope.launch { guard { it.acceptVerificationRequest() } }
    }

    /** The emojis match. */
    fun confirm() {
        _step.value = VerificationStep.Confirming
        scope.launch { guard { it.approveVerification() } }
    }

    /** The emojis don't match: cancels, as the exchange may be under attack. */
    fun mismatch() {
        scope.launch { guard { it.declineVerification() } }
    }

    /** Stop whatever is in progress (decline an incoming request, or cancel ours). */
    fun cancel() {
        val wasActive = _step.value !is VerificationStep.Idle
        withdrawn = null
        acceptNext = false
        _step.value = VerificationStep.Idle
        if (wasActive) scope.launch { runCatching { attach()?.cancelVerification() } }
    }

    /** Back to idle after a finished, cancelled or failed flow. */
    fun dismiss() {
        _step.value = VerificationStep.Idle
    }

    private suspend fun guard(call: suspend (SessionVerificationController) -> Unit) {
        try {
            val c = attach() ?: error("Verification isn't available yet")
            call(c)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _step.value = VerificationStep.Failed
        }
    }

    override fun close() {
        runCatching { controller?.setDelegate(null) }
        controller?.close()
        controller = null
    }

    private companion object {
        const val ASK_AGAIN_DELAY_MS = 1_500L

        /** Longer than [ASK_AGAIN_DELAY_MS], plus the way there. */
        const val REPLACED_WITHIN_MS = 5_000L

        /** A push, a cold start and a first sync. */
        const val PHONE_WAKES_WITHIN_MS = 12_000L
    }
}
