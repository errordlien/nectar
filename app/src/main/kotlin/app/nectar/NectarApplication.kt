package app.nectar

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import app.nectar.calls.CallNotifier
import app.nectar.calls.CallRedirector
import app.nectar.calls.ContactsCallBack
import app.nectar.calls.matrix.MatrixCallController
import app.nectar.core.matrix.AppState
import app.nectar.core.matrix.KeystoreSessionStore
import app.nectar.core.matrix.MatrixPlatform
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.net.PostQuantumTls
import app.nectar.core.matrix.push.MatrixPush
import app.nectar.lock.AppLock
import app.nectar.lock.LockableActivity
import app.nectar.prefs.AppPrefs
import app.nectar.push.BridgeAlertNotifier
import app.nectar.push.GooglePush
import app.nectar.push.MessageNotifier
import app.nectar.push.PushManager
import app.nectar.scheduling.WorkDeviceScheduler
import app.nectar.share.IncomingShare
import app.nectar.share.ShareHistory
import app.nectar.shortcuts.ChatShortcuts
import app.nectar.translation.AutoTranslateRooms
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Settings > Bridges was asked for from outside the UI. [signInTo] is a bridge
 * id. Not a data class: tapping the same alert again is a new request.
 */
class BridgesRequest(val signInTo: String?)

class NectarApplication : Application() {

    /** Lives as long as the process; owns work that must outlive any screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Manual DI for now; swap for Metro/Hilt once there's more than one graph node.
    lateinit var sessionController: SessionController
        private set

    /** On-device fallback for send-later (WorkManager + exact alarms). */
    lateinit var deviceScheduler: WorkDeviceScheduler
        private set

    /** The in-app Matrix call, if there's one. */
    lateinit var matrixCalls: MatrixCallController
        private set

    /** Rings for Matrix calls, and for bridged ones, which it hands off (call redirect). */
    lateinit var callNotifier: CallNotifier
        private set
    private fun contactsState() =
        if (::sessionController.isInitialized) sessionController.session.value?.contacts?.state?.value else null

    val callRedirector = CallRedirector(
        // A bridged caller merged with a Matrix account can be called back there.
        matrixCallBack = ContactsCallBack(::contactsState),
        contacts = ::contactsState,
    )

    /** Chat notifications from push. */
    lateinit var messageNotifier: MessageNotifier
        private set

    /** Notifications for bridges that signed you out or stopped. */
    lateinit var bridgeAlerts: BridgeAlertNotifier
        private set

    private fun clearNotifications(roomId: String) {
        messageNotifier.clearRoom(roomId)
        bridgeAlerts.clearRoom(roomId)
    }

    /** Push registration (Google or UnifiedPush) and push handling. */
    lateinit var pushManager: PushManager
        private set

    /** Hides Nectar's screens until the phone's owner unlocks them, if they turned that on. */
    lateinit var appLock: AppLock
        private set

    /** The conversation on screen while the app is resumed, so it doesn't notify. */
    @Volatile
    var visibleRoomId: String? = null
        set(value) {
            // Coming back locked, the chat resumes for a moment before the lock screen takes its place.
            field = value.takeUnless { appLock.locked.value }
            field?.let { clearNotifications(it) }
        }

    /** The other rooms merged into the visible conversation (a linked contact's other networks). */
    @Volatile
    var visibleLinkedRoomIds: Set<String> = emptySet()
        set(value) {
            field = if (appLock.locked.value) emptySet() else value
            field.forEach { clearNotifications(it) }
        }

    private val _roomRequests = Channel<String>(Channel.CONFLATED)

    /** Rooms something outside the UI (e.g. the call screen) wants opened. */
    val roomRequests: Flow<String> = _roomRequests.receiveAsFlow()

    fun requestOpenRoom(roomId: String) {
        _roomRequests.trySend(roomId)
    }

    private val _bridgeRequests = Channel<BridgesRequest>(Channel.CONFLATED)

    /** Tapped bridge alerts, waiting for the signed-in UI to open the bridges. */
    val bridgeRequests: Flow<BridgesRequest> = _bridgeRequests.receiveAsFlow()

    private var pendingBridges: Job? = null

    /**
     * Opens the bridges, and starts signing in to [signInTo] if it's not null.
     * Waits for the app lock, as a share does: a sign-in started behind it would be lost.
     */
    fun requestBridges(signInTo: String?) {
        pendingBridges?.cancel()
        pendingBridges = appScope.launch {
            appLock.locked.first { !it }
            _bridgeRequests.trySend(BridgesRequest(signInTo))
        }
    }

    private val _shareRequests = Channel<IncomingShare>(Channel.CONFLATED)

    /** Things shared into Nectar from other apps ("Share via"), waiting for a chat. */
    val shareRequests: Flow<IncomingShare> = _shareRequests.receiveAsFlow()

    private var pendingShare: Job? = null

    /**
     * Waits for the app lock. What's behind the lock screen is about to leave the screen,
     * and would take the share with it: a share's files are only remembered, not saved.
     */
    fun requestShare(share: IncomingShare) {
        pendingShare?.cancel()
        pendingShare = appScope.launch {
            appLock.locked.first { !it }
            _shareRequests.trySend(share)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        PostQuantumTls.install()?.let { Log.w("Nectar", "Post-quantum TLS is off for app requests", it) }
        MatrixPlatform.init(this, debug = debuggable)
        val prefs = AppPrefs.get(this)
        appLock = AppLock(
            enabled = { prefs.state.value.appLock },
            lockAfter = { prefs.state.value.lockAfter },
            now = SystemClock::elapsedRealtime,
        )
        watchLockableScreens()
        GooglePush.init(this)
        deviceScheduler = WorkDeviceScheduler(this)
        sessionController = SessionController(
            sessionManager = MatrixSessionManager(
                filesDir = filesDir,
                cacheDir = cacheDir,
                oauthConfiguration = OAuthClient.configuration,
                ssoRedirectUri = OAuthClient.SSO_REDIRECT_URI,
                sessionStore = KeystoreSessionStore(this),
                deviceName = "Nectar Android",
            ),
            scope = appScope,
            scheduledDir = File(filesDir, "scheduled"),
            deviceScheduler = deviceScheduler,
        )
        matrixCalls = MatrixCallController(appScope, sessionController)
        callNotifier = CallNotifier(this, appScope, isInCall = { matrixCalls.current.value?.roomId == it })
        messageNotifier = MessageNotifier(this, hideContent = { prefs.state.value.hidesNotificationText(appLock.isClosed) })
        bridgeAlerts = BridgeAlertNotifier(this)
        pushManager = PushManager(
            context = this,
            scope = appScope,
            sessions = sessionController,
            calls = callNotifier,
            messages = messageNotifier,
            bridgeAlerts = bridgeAlerts,
            isRoomVisible = { it == visibleRoomId || it in visibleLinkedRoomIds },
        )
        appScope.launch {
            var signedInAs: String? = null
            sessionController.session.collectLatest { session ->
                // Sign-out or a new account: nothing of the old one may keep ringing.
                // Not on a cold start, though: a push may already be ringing for this account.
                if (signedInAs != null && signedInAs != session?.userId) callNotifier.reset()
                signedInAs = session?.userId
                session?.calls?.signals?.collect { callNotifier.onSignal(it) }
            }
        }
        appScope.launch {
            // Joined from the chat rather than the notification: stop ringing all the same.
            matrixCalls.current.map { it?.roomId }.distinctUntilChanged().filterNotNull().collect {
                callNotifier.handled(it)
                callNotifier.clearMissed(it)
            }
        }
        appScope.launch {
            // Just locked, or just turned on: what's already in the shade shouldn't go on showing messages.
            combine(prefs.state, appLock.locked) { p, locked -> p.hidesNotificationText(locked) }
                .distinctUntilChanged().filter { it }.collect {
                    messageNotifier.hideShown()
                }
        }
        appScope.launch {
            sessionController.state.collect { appLock.signedOut = it is AppState.LoggedOut }
        }
        appScope.launch {
            // The app icon's long-press menu shouldn't keep a signed-out account's chats.
            sessionController.state.collect {
                if (it is AppState.LoggedOut) {
                    ChatShortcuts.clearRecent(this@NectarApplication)
                    ShareHistory.get(this@NectarApplication).clear()
                    AutoTranslateRooms.clear(this@NectarApplication)
                }
            }
        }
        appScope.launch {
            var registeredFor: MatrixPush? = null
            combine(sessionController.push, sessionController.state) { push, state ->
                push to (state is AppState.LoggedOut)
            }.collect { (push, loggedOut) ->
                if (push != null && push !== registeredFor) {
                    registeredFor = push
                    pushManager.onSignedIn()
                    pushManager.watchSync(push)
                } else if (loggedOut && registeredFor != null) {
                    registeredFor = null
                    pushManager.onSignedOut()
                }
            }
        }
    }

    private var lockTimer: Job? = null

    /** Locks on time in the background, so the notifications already in the shade lose their text then. */
    private suspend fun lockWhenDue() {
        while (true) {
            val wait = appLock.lockDueIn ?: return
            if (wait <= 0) return appLock.lockIfDue()
            // In short steps: delay() stands still while the phone sleeps.
            delay(wait.coerceAtMost(30_000))
        }
    }

    private fun watchLockableScreens() = registerActivityLifecycleCallbacks(
        object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity !is LockableActivity) return
                lockTimer?.cancel()
                appLock.onStarted()
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity is LockableActivity) appLock.onResumed()
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity !is LockableActivity) return
                appLock.onStopped(activity.isChangingConfigurations)
                lockTimer?.cancel()
                lockTimer = appScope.launch { lockWhenDue() }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        },
    )
}
