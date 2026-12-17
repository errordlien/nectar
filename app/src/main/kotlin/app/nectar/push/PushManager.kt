package app.nectar.push

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import app.nectar.SessionController
import app.nectar.calls.CallNotifier
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.PushGateway
import app.nectar.core.matrix.push.PushNotification
import app.nectar.core.matrix.push.PushPayload
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.ResolvedDistributor

/** Where push stands, for the Notifications screen. */
sealed interface PushStatus {
    /** Signed out, or not looked at yet. */
    data object Idle : PushStatus

    /** The user switched push off in Nectar. */
    data object Off : PushStatus

    /** No UnifiedPush distributor app is installed. */
    data object NoDistributor : PushStatus

    /** Distributors are installed but the user hasn't picked one. */
    data object NotChosen : PushStatus

    data class Registering(val distributor: String) : PushStatus

    data class Active(val distributor: String, val gateway: String) : PushStatus

    data class Failed(val distributor: String?, val message: String) : PushStatus
}

/** One line of the notification troubleshooter. */
data class PushCheck(
    val title: String,
    /** True passed, false failed, null is a warning or just information. */
    val ok: Boolean?,
    val detail: String,
)

/**
 * UnifiedPush for Nectar: picks the distributor, registers the Matrix pusher
 * with the homeserver, and turns pushes into notifications.
 *
 * Flow: [UnifiedPush.register] → distributor calls back with an endpoint →
 * we find the Matrix gateway for it → `set_pusher` on the homeserver. Later
 * the homeserver pushes `{room_id, event_id}` through the gateway; we fetch and
 * decrypt that event with the SDK and show it (or ring, for calls).
 */
class PushManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sessions: SessionController,
    private val calls: CallNotifier,
    private val messages: MessageNotifier,
    /** True for rooms on screen right now (one chat, or a linked contact's merged chat), which shouldn't notify. */
    private val isRoomVisible: (String) -> Boolean,
) {
    private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    private val _status = MutableStateFlow<PushStatus>(PushStatus.Idle)
    val status: StateFlow<PushStatus> = _status.asStateFlow()

    /** Called once the account's session is up (sign-in, or app start). */
    fun onSignedIn() {
        if (prefs.getBoolean(KEY_OFF, false)) {
            _status.value = PushStatus.Off
            return
        }
        val saved = UnifiedPush.getAckDistributor(context)
        if (saved != null) {
            // Re-register every start: the distributor re-sends the endpoint and
            // we re-set the pusher, which repairs one the server dropped.
            register(saved)
            return
        }
        when (val resolved = UnifiedPush.resolveDefaultDistributor(context)) {
            is ResolvedDistributor.Found -> {
                UnifiedPush.saveDistributor(context, resolved.packageName)
                register(resolved.packageName)
            }
            // Asking means an OS chooser; leave that to the Notifications screen.
            ResolvedDistributor.ToSelect -> _status.value = PushStatus.NotChosen
            ResolvedDistributor.NoneAvailable -> _status.value = PushStatus.NoDistributor
        }
    }

    /** Signed out: the server dropped our pushers with the device; drop the registration too. */
    fun onSignedOut() {
        runCatching { UnifiedPush.unregister(context) }
        prefs.edit().remove(KEY_ENDPOINT).remove(KEY_GATEWAY).apply()
        messages.clearAll()
        _status.value = PushStatus.Idle
    }

    /** "Choose push service": the user's default distributor, or the OS chooser. */
    fun choose(activity: Activity) {
        prefs.edit().putBoolean(KEY_OFF, false).apply()
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            val distributor = UnifiedPush.getAckDistributor(context) ?: UnifiedPush.getSavedDistributor(context)
            if (ok && distributor != null) register(distributor) else refreshIdleStatus()
        }
    }

    /** "Change push service": always offers the choice again. */
    fun change(activity: Activity) {
        prefs.edit().putBoolean(KEY_OFF, false).apply()
        UnifiedPush.tryPickDistributor(activity) { ok ->
            val distributor = UnifiedPush.getSavedDistributor(context)
            if (ok && distributor != null) register(distributor) else refreshIdleStatus()
        }
    }

    /** Stops push for this device: removes the pusher, then the registration. */
    fun turnOff() {
        prefs.edit().putBoolean(KEY_OFF, true).apply()
        _status.value = PushStatus.Off
        scope.launch {
            mutex.withLock {
                removeCurrentPusher()
                runCatching { UnifiedPush.unregister(context) }
            }
        }
    }

    // ---- From NectarPushService -------------------------------------------------

    fun onNewEndpoint(endpoint: String) {
        scope.launch {
            mutex.withLock {
                if (prefs.getBoolean(KEY_OFF, false)) return@withLock
                val distributor = UnifiedPush.getAckDistributor(context)
                val push = sessions.awaitPush() ?: return@withLock
                try {
                    val gateway = discoverGateway(endpoint)
                    push.registerPusher(endpoint, gateway, deviceName(), Locale.getDefault().toLanguageTag())
                    val old = prefs.getString(KEY_ENDPOINT, null)
                    if (old != null && old != endpoint) runCatching { push.removePusher(old) }
                    prefs.edit().putString(KEY_ENDPOINT, endpoint).putString(KEY_GATEWAY, gateway).apply()
                    _status.value = PushStatus.Active(label(distributor), gateway)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _status.value = PushStatus.Failed(
                        distributor?.let(::label),
                        "Your homeserver didn't accept the push registration: ${e.message ?: e}",
                    )
                }
            }
        }
    }

    fun onRegistrationFailed(reason: FailedReason) {
        val distributor = UnifiedPush.getSavedDistributor(context)?.let(::label)
        _status.value = PushStatus.Failed(
            distributor,
            when (reason) {
                FailedReason.NETWORK -> "The push service couldn't be reached. Nectar will try again next time it starts."
                FailedReason.ACTION_REQUIRED -> "Open ${distributor ?: "your push app"} and finish setting it up, then try again."
                FailedReason.VAPID_REQUIRED -> "This push service needs a VAPID key, which Matrix pushers don't use. Pick another one."
                else -> "The push service refused the registration."
            },
        )
    }

    fun onUnregistered() {
        scope.launch {
            mutex.withLock {
                removeCurrentPusher()
                if (!prefs.getBoolean(KEY_OFF, false)) refreshIdleStatus()
            }
        }
    }

    /** A push arrived. Runs the fetch under a wake lock; the connector only holds one for 10 s. */
    fun onMessage(content: ByteArray) {
        val payload = PushPayload.parse(content.decodeToString()) ?: return
        val eventId = payload.eventId
        if (eventId != null && eventId.startsWith(TEST_EVENT_PREFIX)) {
            pendingTest?.takeIf { it.first == eventId }?.second?.complete(Unit)
            return
        }
        prefs.edit().putLong(KEY_LAST_PUSH_AT, System.currentTimeMillis()).apply()
        if (payload.isBadgeOnly) {
            // Everything was read elsewhere: clear what we're showing.
            if (payload.unread == 0) messages.clearAll()
            return
        }
        val roomId = payload.roomId ?: return
        if (eventId == null) return
        val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nectar:push")
            .apply { acquire(FETCH_WAKE_MS) }
        scope.launch {
            try {
                val push = sessions.awaitPush()
                val notification = if (push == null) {
                    PushNotification.Fallback(roomId, eventId)
                } else {
                    withContext(Dispatchers.IO) {
                        try {
                            push.fetch(roomId, eventId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            PushNotification.Fallback(roomId, eventId)
                        }
                    }
                }
                notification?.let { show(it, push?.userId) }
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    /**
     * Notify from sync as well as push, for as long as this account's session
     * runs. Called once per session. Events from before the last one seen are
     * skipped so a fresh start doesn't replay old chats.
     */
    fun watchSync(push: MatrixPush) {
        val now = System.currentTimeMillis()
        val since = maxOf(prefs.getLong(KEY_SYNC_SEEN, 0L), now - SYNC_LOOKBACK_MS)
        var newest = since
        scope.launch {
            runCatching {
                push.watchSync { notification, timestamp ->
                    val ts = timestamp ?: System.currentTimeMillis()
                    if (ts <= since) return@watchSync
                    synchronized(this@PushManager) {
                        if (ts > newest) {
                            newest = ts
                            prefs.edit().putLong(KEY_SYNC_SEEN, ts).apply()
                        }
                    }
                    show(notification, push.userId)
                }
            }
        }
    }

    private fun show(notification: PushNotification, ownUserId: String?) {
        // Calls ring even in the open chat; messages there are already on screen.
        if (notification !is PushNotification.Call && isRoomVisible(notification.roomId)) return
        when (notification) {
            is PushNotification.Call -> calls.onSignal(notification.signal)
            is PushNotification.Message -> messages.show(notification, ownUserId ?: "")
            is PushNotification.Invite -> messages.showInvite(notification)
            is PushNotification.Fallback -> messages.showFallback(notification.roomId, notification.eventId)
        }
    }

    // ---- Troubleshooter -----------------------------------------------------------

    @Volatile
    private var pendingTest: Pair<String, CompletableDeferred<Unit>>? = null

    /**
     * Checks every link from homeserver to notification shade, in order, and
     * says which one is broken. Sends a real test push through the gateway.
     */
    suspend fun runChecks(): List<PushCheck> {
        val checks = mutableListOf<PushCheck>()

        val canShow = messages.canShow()
        checks += PushCheck(
            "Android lets Nectar notify",
            canShow,
            if (canShow) "Notifications and the Messages category are allowed." else
                "Notifications or the Messages category are turned off for Nectar in Android settings.",
        )

        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val unrestricted = power.isIgnoringBatteryOptimizations(context.packageName)
        checks += PushCheck(
            "Battery",
            if (unrestricted) true else null,
            if (unrestricted) "Nectar isn't battery-restricted." else
                "Android may delay Nectar in the background. If notifications come late, set Nectar's battery use to Unrestricted. Your push app (e.g. ntfy) needs this too.",
        )

        val status = _status.value
        val endpoint = prefs.getString(KEY_ENDPOINT, null)
        val gateway = prefs.getString(KEY_GATEWAY, null)
        if (status !is PushStatus.Active || endpoint == null || gateway == null) {
            checks += PushCheck(
                "Push app connected",
                false,
                when (status) {
                    PushStatus.NoDistributor -> "No UnifiedPush app is installed. Install ntfy, then tap Turn on."
                    PushStatus.NotChosen, PushStatus.Idle -> "No push app picked yet. Tap Turn on."
                    PushStatus.Off -> "Push is switched off in Nectar."
                    is PushStatus.Registering -> "Still waiting for ${status.distributor} to answer. Open it and check it's running."
                    is PushStatus.Failed -> status.message
                    is PushStatus.Active -> "Registered, but the endpoint wasn't saved. Tap Change push app."
                },
            )
            checks += syncCheck()
            return checks
        }
        checks += PushCheck("Push app connected", true, "${status.distributor}, endpoint ${shorten(endpoint)}")

        val push = sessions.push.value
        if (push != null) {
            checks += try {
                val mine = push.pushers().filter { it.appId == MatrixPush.APP_ID }
                val match = mine.firstOrNull { it.pushkey == endpoint }
                when {
                    match != null -> PushCheck(
                        "Homeserver knows this phone",
                        true,
                        "Pusher registered, sending to ${match.gatewayUrl ?: "?"}.",
                    )
                    mine.isNotEmpty() -> PushCheck(
                        "Homeserver knows this phone",
                        false,
                        "The homeserver has a Nectar pusher, but for a different endpoint. Tap Change push app to re-register.",
                    )
                    else -> PushCheck(
                        "Homeserver knows this phone",
                        false,
                        "The homeserver has no Nectar pusher (it may have dropped it after failed pushes). Tap Change push app to re-register.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PushCheck("Homeserver knows this phone", null, "Couldn't ask the homeserver: ${e.message ?: e}")
            }
        }

        checks += testPush(endpoint, gateway)

        val last = prefs.getLong(KEY_LAST_PUSH_AT, 0L)
        checks += PushCheck(
            "Last push from your homeserver",
            if (last > 0) true else null,
            if (last > 0) {
                android.text.format.DateUtils.getRelativeTimeSpanString(last).toString() + "."
            } else {
                "None yet on this install. If the test above works but real messages never push, your homeserver " +
                    "can't reach the gateway: check Synapse's logs for the pusher, and its ip_range_whitelist if the gateway is on your LAN."
            },
        )
        checks += syncCheck()
        return checks
    }

    private fun syncCheck() = PushCheck(
        "While Nectar is running",
        true,
        "Nectar also notifies from its own sync while it's open or recently used, even without push.",
    )

    /** Posts a fake notification for our pushkey to the gateway and waits for it to come back. */
    private suspend fun testPush(endpoint: String, gateway: String): PushCheck = withContext(Dispatchers.IO) {
        val eventId = TEST_EVENT_PREFIX + System.currentTimeMillis()
        val arrived = CompletableDeferred<Unit>()
        pendingTest = eventId to arrived
        try {
            val body = JSONObject().put(
                "notification",
                JSONObject()
                    .put("event_id", eventId)
                    .put("room_id", TEST_ROOM_ID)
                    .put("counts", JSONObject().put("unread", 1))
                    .put(
                        "devices",
                        JSONArray().put(
                            JSONObject()
                                .put("app_id", MatrixPush.APP_ID)
                                .put("pushkey", endpoint)
                                .put("data", JSONObject().put("format", "event_id_only")),
                        ),
                    ),
            ).toString()
            val (code, answer) = try {
                val connection = URL(gateway).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 15_000
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                return@withContext PushCheck("Test push", false, "Couldn't reach the gateway $gateway: ${e.message ?: e}")
            }
            if (code !in 200..299) {
                return@withContext PushCheck("Test push", false, "The gateway $gateway answered $code: ${answer.take(200)}")
            }
            val rejected = runCatching { JSONObject(answer).optJSONArray("rejected") }.getOrNull()
            if (rejected != null && (0 until rejected.length()).any { rejected.optString(it) == endpoint }) {
                return@withContext PushCheck(
                    "Test push",
                    false,
                    "The gateway rejected this phone's endpoint, so the push app registration is stale. Tap Change push app.",
                )
            }
            val ok = withTimeoutOrNull(TEST_WAIT_MS) { arrived.await() } != null
            if (ok) {
                messages.showTest("Push works: the gateway, your push app and Nectar are connected.")
                PushCheck("Test push", true, "Sent through the gateway and received by Nectar.")
            } else {
                PushCheck(
                    "Test push",
                    false,
                    "The gateway took it but it never arrived. Check your push app is running, connected to its server, and not battery-restricted.",
                )
            }
        } finally {
            pendingTest = null
        }
    }

    private fun shorten(url: String) = if (url.length > 48) url.take(45) + "…" else url

    // ---- Helpers ------------------------------------------------------------------

    private fun register(distributor: String) {
        _status.value = PushStatus.Registering(label(distributor))
        UnifiedPush.register(context, messageForDistributor = "Nectar")
    }

    private fun refreshIdleStatus() {
        _status.value = when (UnifiedPush.resolveDefaultDistributor(context)) {
            ResolvedDistributor.NoneAvailable -> PushStatus.NoDistributor
            else -> PushStatus.NotChosen
        }
    }

    /** Called with [mutex] held. */
    private suspend fun removeCurrentPusher() {
        val endpoint = prefs.getString(KEY_ENDPOINT, null) ?: return
        sessions.push.value?.let { push -> runCatching { push.removePusher(endpoint) } }
        prefs.edit().remove(KEY_ENDPOINT).remove(KEY_GATEWAY).apply()
    }

    /** The push server's own Matrix gateway if it has one, else UnifiedPush's public one. */
    private suspend fun discoverGateway(endpoint: String): String = withContext(Dispatchers.IO) {
        val url = PushGateway.discoveryUrl(endpoint) ?: return@withContext PushGateway.FALLBACK
        val body = try {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                if (connection.responseCode == 200) connection.inputStream.bufferedReader().use { it.readText() } else null
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            null
        }
        if (PushGateway.isMatrixGateway(body)) url else PushGateway.FALLBACK
    }

    private fun label(packageName: String?): String {
        if (packageName == null) return "push service"
        if (packageName == context.packageName) return "Nectar"
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            packageName
        }
    }

    private fun deviceName() = "Nectar on ${Build.MANUFACTURER} ${Build.MODEL}".trim()

    private companion object {
        const val KEY_ENDPOINT = "endpoint"
        const val KEY_GATEWAY = "gateway"
        const val KEY_OFF = "off"
        const val FETCH_WAKE_MS = 60_000L
        const val KEY_LAST_PUSH_AT = "last_push_at"
        const val KEY_SYNC_SEEN = "sync_seen"
        const val SYNC_LOOKBACK_MS = 6 * 60 * 60 * 1000L
        const val TEST_EVENT_PREFIX = "\$nectar_push_test_"
        const val TEST_ROOM_ID = "!nectar_push_test:nectar.invalid"
        const val TEST_WAIT_MS = 20_000L
    }
}
