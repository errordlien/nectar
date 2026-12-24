package app.nectar.push

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import app.nectar.BuildConfig
import app.nectar.core.matrix.SessionController
import app.nectar.calls.CallNotifier
import app.nectar.core.matrix.honeycomb.BridgeAlert
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.core.matrix.push.MessageRule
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

/** How pushes reach this phone. */
enum class PushTransport {
    /** Google's Firebase Cloud Messaging, through the user's Sygnal gateway. */
    GOOGLE,

    /** A UnifiedPush distributor app (ntfy, NextPush, Sunup, …). */
    UNIFIED_PUSH,
}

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
 * Push for Nectar: registers the Matrix pusher with the homeserver and turns
 * pushes into notifications. Google push (FCM) is the default wherever the
 * build has a Firebase project and the phone has Play services; a UnifiedPush
 * app is the alternative (and the only option on phones without Google).
 *
 * Google: FCM token → `set_pusher` with the Sygnal gateway (by default the
 * homeserver's own `/_matrix/push/v1/notify`) under [MatrixPush.APP_ID_FCM].
 * UnifiedPush: [UnifiedPush.register] → distributor calls back with an
 * endpoint → we find the Matrix gateway for it → `set_pusher`.
 * Either way the homeserver later pushes `{room_id, event_id}` through the
 * gateway; we fetch and decrypt that event with the SDK and show it (or ring,
 * for calls).
 */
class PushManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sessions: SessionController,
    private val calls: CallNotifier,
    private val messages: MessageNotifier,
    private val bridgeAlerts: BridgeAlertNotifier,
    /** True for rooms on screen right now (one chat, or a linked contact's merged chat), which shouldn't notify. */
    private val isRoomVisible: (String) -> Boolean,
) {
    private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    private val _status = MutableStateFlow<PushStatus>(PushStatus.Idle)
    val status: StateFlow<PushStatus> = _status.asStateFlow()

    /** True if this build and phone can use Google push. */
    val googleAvailable: Boolean by lazy { GooglePush.isAvailable(context) }

    private val _transport = MutableStateFlow(currentTransport())

    /** Which push service is in use (or would be, once turned on). */
    val transport: StateFlow<PushTransport> = _transport.asStateFlow()

    private fun currentTransport(): PushTransport {
        val saved = prefs.getString(KEY_TRANSPORT, null)
        return when {
            saved == TRANSPORT_UP -> PushTransport.UNIFIED_PUSH
            googleAvailable -> PushTransport.GOOGLE
            else -> PushTransport.UNIFIED_PUSH
        }
    }

    private fun setTransport(transport: PushTransport) {
        prefs.edit()
            .putString(KEY_TRANSPORT, if (transport == PushTransport.GOOGLE) TRANSPORT_GOOGLE else TRANSPORT_UP)
            .putBoolean(KEY_OFF, false)
            .apply()
        _transport.value = transport
    }

    /** Called once the account's session is up (sign-in, or app start). */
    fun onSignedIn() {
        if (prefs.getBoolean(KEY_OFF, false)) {
            _status.value = PushStatus.Off
            return
        }
        _transport.value = currentTransport()
        if (_transport.value == PushTransport.GOOGLE) {
            // Moving over from a UnifiedPush app: let it drop our subscription.
            if (UnifiedPush.getAckDistributor(context) != null) runCatching { UnifiedPush.unregister(context) }
            // Re-register every start, which repairs a pusher the server dropped.
            registerGoogle()
            return
        }
        GooglePush.setEnabled(false)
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
        GooglePush.setEnabled(false)
        prefs.edit().remove(KEY_ENDPOINT).remove(KEY_GATEWAY).remove(KEY_APP_ID).apply()
        messages.clearAll()
        bridgeAlerts.clearAll()
        LowPriorityRooms.clear(context)
        _status.value = PushStatus.Idle
    }

    /** "Turn on": Google push where available, else the user's default distributor or the OS chooser. */
    fun choose(activity: Activity) {
        if (currentTransport() == PushTransport.GOOGLE) {
            useGoogle()
            return
        }
        setTransport(PushTransport.UNIFIED_PUSH)
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            val distributor = UnifiedPush.getAckDistributor(context) ?: UnifiedPush.getSavedDistributor(context)
            if (ok && distributor != null) register(distributor) else refreshIdleStatus()
        }
    }

    /** "Use a UnifiedPush app": always offers the choice of distributor. */
    fun change(activity: Activity) {
        setTransport(PushTransport.UNIFIED_PUSH)
        GooglePush.setEnabled(false)
        UnifiedPush.tryPickDistributor(activity) { ok ->
            val distributor = UnifiedPush.getSavedDistributor(context)
            if (ok && distributor != null) register(distributor) else refreshIdleStatus()
        }
    }

    /** "Use Google push": switches from a UnifiedPush app to FCM. */
    fun useGoogle() {
        if (!googleAvailable) return
        setTransport(PushTransport.GOOGLE)
        // Our onUnregistered ignores this now that Google is the transport.
        runCatching { UnifiedPush.unregister(context) }
        registerGoogle()
    }

    /** Stops push for this device: removes the pusher, then the registration. */
    fun turnOff() {
        prefs.edit().putBoolean(KEY_OFF, true).apply()
        _status.value = PushStatus.Off
        scope.launch {
            mutex.withLock {
                removeCurrentPusher()
                runCatching { UnifiedPush.unregister(context) }
                GooglePush.setEnabled(false)
                GooglePush.deleteToken()
            }
        }
    }

    /**
     * The gateway Google push goes through: the user's own setting, else the
     * build's default, else the homeserver's `/_matrix/push/v1/notify`.
     */
    fun googleGateway(): String? =
        prefs.getString(KEY_FCM_GATEWAY, null)?.ifBlank { null }
            ?: BuildConfig.FCM_GATEWAY.ifBlank { null }
            ?: sessions.push.value?.homeserverUrl?.let(PushGateway::forHomeserver)

    /** True if the user set their own gateway for Google push. */
    val googleGatewayIsCustom: Boolean get() = !prefs.getString(KEY_FCM_GATEWAY, null).isNullOrBlank()

    /**
     * Sets (or with null, resets) the Google push gateway and re-registers.
     * A bare origin gets the standard notify path. Returns false for a URL
     * that isn't http(s).
     */
    fun setGoogleGateway(url: String?): Boolean {
        val value = url?.trim()?.ifBlank { null }?.let { raw ->
            if (!PushGateway.isValidUrl(raw)) return false
            val path = runCatching { java.net.URI(raw).path }.getOrNull()
            if (path.isNullOrEmpty() || path == "/") raw.trimEnd('/') + PushGateway.NOTIFY_PATH else raw
        }
        prefs.edit().apply { if (value == null) remove(KEY_FCM_GATEWAY) else putString(KEY_FCM_GATEWAY, value) }.apply()
        if (_transport.value == PushTransport.GOOGLE && !prefs.getBoolean(KEY_OFF, false)) registerGoogle()
        return true
    }

    // ---- Google push (from NectarFcmService) --------------------------------------

    fun onNewFcmToken(token: String) {
        if (prefs.getBoolean(KEY_OFF, false) || _transport.value != PushTransport.GOOGLE) return
        scope.launch { registerWithHomeserver(token, MatrixPush.APP_ID_FCM, GooglePush.LABEL) { googleGateway() } }
    }

    /**
     * A Google push. [priority] and [originalPriority] are what FCM delivered
     * and what the sender asked for (RemoteMessage.PRIORITY_*), kept for the
     * troubleshooter: normal priority waits while the phone is idle.
     */
    fun onFcmMessage(data: Map<String, String>, priority: Int, originalPriority: Int) {
        val payload = PushPayload.fromData(data) ?: return
        val eventId = payload.eventId
        if (eventId != null && !eventId.startsWith(TEST_EVENT_PREFIX) && !payload.isBadgeOnly) {
            val value = when {
                priority == FCM_PRIORITY_HIGH -> PRIORITY_HIGH
                originalPriority == FCM_PRIORITY_HIGH -> PRIORITY_LOWERED
                else -> PRIORITY_NORMAL
            }
            prefs.edit().putString(KEY_LAST_PRIORITY, value).apply()
        }
        onPayload(payload)
    }

    /** Switches the account's ordinary-message rule to notify with a sound (see [app.nectar.core.matrix.push.MessageRule]). */
    suspend fun makeMessagesInstant(): Boolean {
        val push = sessions.push.value ?: return false
        return try {
            push.makeMessageRuleLoud()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun registerGoogle() {
        _status.value = PushStatus.Registering(GooglePush.LABEL)
        GooglePush.setEnabled(true)
        scope.launch {
            val token = try {
                GooglePush.token()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _status.value = PushStatus.Failed(
                    GooglePush.LABEL,
                    "Google push couldn't give Nectar a token: ${e.message ?: e}. Check Google Play services is up to date and signed in.",
                )
                return@launch
            }
            registerWithHomeserver(token, MatrixPush.APP_ID_FCM, GooglePush.LABEL) { googleGateway() }
        }
    }

    // ---- UnifiedPush (from NectarPushService) --------------------------------------

    fun onNewEndpoint(endpoint: String) {
        if (_transport.value != PushTransport.UNIFIED_PUSH) return
        val distributor = UnifiedPush.getAckDistributor(context)
        scope.launch {
            registerWithHomeserver(endpoint, MatrixPush.APP_ID, label(distributor)) { discoverGateway(endpoint) }
        }
    }

    /**
     * `set_pusher` for [pushkey], replacing whichever pusher this phone had
     * before (another endpoint, or the other push service).
     */
    private suspend fun registerWithHomeserver(
        pushkey: String,
        appId: String,
        label: String,
        gatewayFor: suspend () -> String?,
    ) {
        mutex.withLock {
            if (prefs.getBoolean(KEY_OFF, false)) return
            val push = sessions.awaitPush() ?: return
            try {
                val gateway = gatewayFor() ?: run {
                    _status.value = PushStatus.Failed(
                        label,
                        "Nectar doesn't know where your push gateway is. Set it under Gateway below.",
                    )
                    return
                }
                push.registerPusher(pushkey, gateway, deviceName(), Locale.getDefault().toLanguageTag(), appId)
                val oldKey = prefs.getString(KEY_ENDPOINT, null)
                val oldApp = prefs.getString(KEY_APP_ID, null) ?: MatrixPush.APP_ID
                if (oldKey != null && (oldKey != pushkey || oldApp != appId)) {
                    runCatching { push.removePusher(oldKey, oldApp) }
                }
                prefs.edit()
                    .putString(KEY_ENDPOINT, pushkey)
                    .putString(KEY_GATEWAY, gateway)
                    .putString(KEY_APP_ID, appId)
                    .apply()
                _status.value = PushStatus.Active(label, gateway)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _status.value = PushStatus.Failed(
                    label,
                    "Your homeserver didn't accept the push registration: ${e.message ?: e}",
                )
            }
        }
    }

    fun onRegistrationFailed(reason: FailedReason) {
        if (_transport.value != PushTransport.UNIFIED_PUSH) return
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
        if (_transport.value != PushTransport.UNIFIED_PUSH) return
        scope.launch {
            mutex.withLock {
                removeCurrentPusher()
                if (!prefs.getBoolean(KEY_OFF, false)) refreshIdleStatus()
            }
        }
    }

    /** A UnifiedPush message arrived. */
    fun onMessage(content: ByteArray) {
        PushPayload.parse(content.decodeToString())?.let(::onPayload)
    }

    /**
     * A push arrived. The fetch runs in [PushFetchWorker], not here: the push
     * services return straight away, and a closed app's process is then frozen
     * or killed before a plain coroutine could finish.
     */
    private fun onPayload(payload: PushPayload) {
        val eventId = payload.eventId
        if (eventId != null && eventId.startsWith(TEST_EVENT_PREFIX)) {
            pendingTest?.takeIf { it.first == eventId }?.second?.complete(Unit)
            return
        }
        prefs.edit().putLong(KEY_LAST_PUSH_AT, System.currentTimeMillis()).apply()
        // Badge-only pushes (unread counts changing, e.g. read on another device or
        // by a bridge) never clear notifications: only a swipe or opening the chat does.
        if (payload.isBadgeOnly) return
        val roomId = payload.roomId ?: return
        if (eventId == null) return
        PushFetchWorker.enqueue(context, roomId, eventId)
    }

    /** Fetches a pushed event and shows it; called by [PushFetchWorker]. */
    suspend fun fetchAndShow(roomId: String, eventId: String) {
        // A cold start restores the session and sets up sync first, which can be slow.
        val push = sessions.awaitPush(COLD_START_WAIT_MS)
        val notification = if (push == null) {
            PushNotification.Fallback(roomId, eventId)
        } else {
            withContext(Dispatchers.IO) {
                try {
                    // Outer null: timed out (notify vaguely). Inner null: push rules said don't notify.
                    val fetched = withTimeoutOrNull(FETCH_TIMEOUT_MS) { Fetched(push.fetch(roomId, eventId)) }
                    if (fetched == null) PushNotification.Fallback(roomId, eventId) else fetched.notification
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PushNotification.Fallback(roomId, eventId)
                }
            }
        }
        notification ?: return
        val lowPriority = isLowPriority(push, notification.roomId)
        withContext(Dispatchers.Main) { show(notification, push?.userId, lowPriority) }
    }

    /**
     * Whether [roomId] is a low-priority chat, whose notifications go to the
     * silent section. Asks the session's store when it's ready (and remembers
     * the answer), otherwise uses what was last remembered.
     */
    private suspend fun isLowPriority(push: MatrixPush?, roomId: String): Boolean {
        val known = push?.let { withTimeoutOrNull(LOW_PRIORITY_LOOKUP_MS) { it.isLowPriority(roomId) } }
        if (known != null) {
            LowPriorityRooms.set(context, roomId, known)
            return known
        }
        return LowPriorityRooms.contains(context, roomId)
    }

    private class Fetched(val notification: PushNotification?)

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
                    // Looking up the room's tag is a store read, so it runs off the SDK's callback thread.
                    scope.launch { show(notification, push.userId, isLowPriority(push, notification.roomId)) }
                }
            }
        }
    }

    private fun show(notification: PushNotification, ownUserId: String?, lowPriority: Boolean) {
        val alert = (notification as? PushNotification.Message)?.bridgeAlert
        if (alert != null) {
            messages.shownElsewhere(notification.roomId, notification.eventId)
            // The end of a problem still updates its notification when the chat is open.
            if (!isRoomVisible(notification.roomId) || alert.problem == BridgeAlert.Problem.Connected) {
                bridgeAlerts.show(notification, alert, lowPriority)
            }
            return
        }
        // Calls ring even in the open chat; messages there are already on screen.
        if (notification !is PushNotification.Call && isRoomVisible(notification.roomId)) return
        when (notification) {
            is PushNotification.Call -> calls.onSignal(notification.signal)
            is PushNotification.Message -> messages.show(notification, ownUserId ?: "", lowPriority)
            is PushNotification.Invite -> messages.showInvite(notification)
            is PushNotification.Fallback -> messages.showFallback(notification.roomId, notification.eventId, lowPriority)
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
        val google = _transport.value == PushTransport.GOOGLE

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
                "Android may delay Nectar in the background. If notifications come late, set Nectar's battery use to Unrestricted." +
                    if (google) "" else " Your push app (e.g. ntfy) needs this too.",
        )

        val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isBackgroundRestricted
        if (restricted) {
            checks += PushCheck(
                "Background use",
                false,
                "Nectar's battery use is set to Restricted, so Android stops it from getting pushes while it's closed. " +
                    "Set it to Unrestricted (or Optimised) in Nectar's Android settings → Battery.",
            )
        }

        if (google) {
            checks += PushCheck(
                "Google Play services",
                GooglePush.hasPlayServices(context),
                if (GooglePush.hasPlayServices(context)) "Installed." else
                    "Not on this phone, so Google push can't work. Use a UnifiedPush app instead.",
            )
        }

        val status = _status.value
        val endpoint = prefs.getString(KEY_ENDPOINT, null)
        val gateway = prefs.getString(KEY_GATEWAY, null)
        val appId = prefs.getString(KEY_APP_ID, null) ?: MatrixPush.APP_ID
        val connectedTitle = if (google) "Google push connected" else "Push app connected"
        if (status !is PushStatus.Active || endpoint == null || gateway == null) {
            checks += PushCheck(
                connectedTitle,
                false,
                when (status) {
                    PushStatus.NoDistributor -> "No UnifiedPush app is installed. Install ntfy, then tap Turn on."
                    PushStatus.NotChosen, PushStatus.Idle -> "No push app picked yet. Tap Turn on."
                    PushStatus.Off -> "Push is switched off in Nectar."
                    is PushStatus.Registering -> "Still waiting for ${status.distributor} to answer. Open it and check it's running."
                    is PushStatus.Failed -> status.message
                    is PushStatus.Active -> "Registered, but the endpoint wasn't saved. Tap Try again."
                },
            )
            checks += syncCheck()
            return checks
        }
        checks += PushCheck(
            connectedTitle,
            true,
            if (google) "Token ${shorten(endpoint)}" else "${status.distributor}, endpoint ${shorten(endpoint)}",
        )

        val push = sessions.push.value
        if (push != null) {
            checks += try {
                val mine = push.pushers().filter { it.appId == appId }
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
                        "The homeserver has a Nectar pusher, but for a different ${if (google) "token" else "endpoint"}. Re-register with Try again or by turning push off and on.",
                    )
                    else -> PushCheck(
                        "Homeserver knows this phone",
                        false,
                        "The homeserver has no Nectar pusher (it may have dropped it after failed pushes). Re-register by turning push off and on.",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PushCheck("Homeserver knows this phone", null, "Couldn't ask the homeserver: ${e.message ?: e}")
            }
        }

        checks += testPush(endpoint, gateway, appId, google)
        if (google && push != null) checks += priorityCheck(push)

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

    /**
     * Whether ordinary messages (unencrypted group chats, most bridged chats)
     * push as high priority. Normal-priority Google pushes are held while the
     * phone is idle, which looks exactly like "no notifications when the app
     * is closed".
     */
    private suspend fun priorityCheck(push: MatrixPush): PushCheck {
        val last = when (prefs.getString(KEY_LAST_PRIORITY, null)) {
            PRIORITY_HIGH -> " The last message push arrived as high priority."
            PRIORITY_NORMAL -> " The last message push arrived as normal priority, so it may have waited."
            PRIORITY_LOWERED -> " Google lowered the last message push to normal priority: this happens when " +
                "high-priority pushes often don't show a notification (e.g. unread-count updates)."
            else -> ""
        }
        val rule = try {
            push.messageRule()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return PushCheck(INSTANT_CHECK, null, "Couldn't read your account's push rules: ${e.message ?: e}.$last")
        }
        return when (rule) {
            MessageRule.LOUD -> PushCheck(
                INSTANT_CHECK,
                if (prefs.getString(KEY_LAST_PRIORITY, null) == PRIORITY_LOWERED) null else true,
                "Messages in group and bridged chats push as high priority.$last",
            )
            MessageRule.QUIET -> PushCheck(
                INSTANT_CHECK,
                false,
                "Your account notifies for group and bridged chats without a sound, so Synapse sends those pushes " +
                    "as low priority (unless the chat is encrypted) and Android holds them while the phone is idle, " +
                    "sometimes for hours. Tap \"Make all chats push instantly\" below.$last",
            )
            MessageRule.OFF -> PushCheck(
                INSTANT_CHECK,
                null,
                "Your account is set not to notify for ordinary messages in group and bridged chats, so they never push.$last",
            )
        }
    }

    private fun syncCheck() = PushCheck(
        "While Nectar is running",
        true,
        "Nectar also notifies from its own sync while it's open or recently used, even without push.",
    )

    /** Posts a fake notification for our pushkey to the gateway and waits for it to come back. */
    private suspend fun testPush(endpoint: String, gateway: String, appId: String, google: Boolean): PushCheck = withContext(Dispatchers.IO) {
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
                                .put("app_id", appId)
                                .put("pushkey", endpoint)
                                .put("data", JSONObject().put("format", "event_id_only")),
                        ),
                    ),
            ).toString()
            var server: String? = null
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
                    server = connection.getHeaderField("Server")
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                return@withContext PushCheck(
                    "Test push",
                    false,
                    "Couldn't reach the gateway $gateway: ${e.message ?: e}" +
                        if (google) ". Check Sygnal is running and your reverse proxy sends this URL to it." else "",
                )
            }
            if (code !in 200..299) {
                val why = PushGateway.explainFailure(
                    code = code,
                    body = answer,
                    server = server,
                    google = google,
                    firebaseProject = BuildConfig.FCM_PROJECT_ID.takeIf { google },
                )
                return@withContext PushCheck("Test push", false, "$why\n\nGateway: $gateway")
            }
            val rejected = runCatching { JSONObject(answer).optJSONArray("rejected") }.getOrNull()
            if (rejected != null && (0 until rejected.length()).any { rejected.optString(it) == endpoint }) {
                return@withContext PushCheck(
                    "Test push",
                    false,
                    if (google) {
                        "The gateway rejected this phone's token. Check Sygnal's config has an apps: entry named $appId " +
                            "using the same Firebase project as this build, and look at Sygnal's log for the reason."
                    } else {
                        "The gateway rejected this phone's endpoint, so the push app registration is stale. Tap Change push app."
                    },
                )
            }
            val ok = withTimeoutOrNull(TEST_WAIT_MS) { arrived.await() } != null
            if (ok) {
                messages.showTest(
                    if (google) "Push works: the gateway, Google and Nectar are connected."
                    else "Push works: the gateway, your push app and Nectar are connected.",
                )
                PushCheck("Test push", true, "Sent through the gateway and received by Nectar.")
            } else {
                PushCheck(
                    "Test push",
                    false,
                    if (google) {
                        "The gateway took it but it never arrived. Check Sygnal's log: the Firebase project id or service " +
                            "account key may not match this build's Firebase project."
                    } else {
                        "The gateway took it but it never arrived. Check your push app is running, connected to its server, and not battery-restricted."
                    },
                )
            }
        } finally {
            pendingTest = null
        }
    }

    private fun shorten(url: String) = if (url.length > 48) url.take(45) + "…" else url

    // ---- Helpers ------------------------------------------------------------------

    private fun register(distributor: String) {
        GooglePush.setEnabled(false)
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
        val appId = prefs.getString(KEY_APP_ID, null) ?: MatrixPush.APP_ID
        sessions.push.value?.let { push -> runCatching { push.removePusher(endpoint, appId) } }
        prefs.edit().remove(KEY_ENDPOINT).remove(KEY_GATEWAY).remove(KEY_APP_ID).apply()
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

    companion object {
        /** Title of the troubleshooter line that [makeMessagesInstant] fixes. */
        const val INSTANT_CHECK = "Instant delivery"

        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_GATEWAY = "gateway"
        private const val KEY_OFF = "off"
        private const val KEY_APP_ID = "app_id"
        private const val KEY_TRANSPORT = "transport"
        private const val KEY_FCM_GATEWAY = "fcm_gateway"
        private const val TRANSPORT_GOOGLE = "google"
        private const val TRANSPORT_UP = "unifiedpush"
        private const val COLD_START_WAIT_MS = 45_000L
        private const val FETCH_TIMEOUT_MS = 40_000L
        /** Reading a room's tags from the local store; past this, the remembered answer is used. */
        private const val LOW_PRIORITY_LOOKUP_MS = 3_000L
        private const val KEY_LAST_PUSH_AT = "last_push_at"
        private const val KEY_LAST_PRIORITY = "last_push_priority"
        private const val PRIORITY_HIGH = "high"
        private const val PRIORITY_NORMAL = "normal"
        private const val PRIORITY_LOWERED = "lowered"

        // RemoteMessage.PRIORITY_HIGH; kept here so this file needs no Firebase import.
        private const val FCM_PRIORITY_HIGH = 1
        private const val KEY_SYNC_SEEN = "sync_seen"
        private const val SYNC_LOOKBACK_MS = 6 * 60 * 60 * 1000L
        private const val TEST_EVENT_PREFIX = "\$nectar_push_test_"
        private const val TEST_ROOM_ID = "!nectar_push_test:nectar.invalid"
        private const val TEST_WAIT_MS = 20_000L
    }
}
