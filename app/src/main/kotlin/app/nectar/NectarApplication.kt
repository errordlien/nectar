package app.nectar

import android.app.Application
import android.content.pm.ApplicationInfo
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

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

    /** Push registration (Google or UnifiedPush) and push handling. */
    lateinit var pushManager: PushManager
        private set

    /** The conversation on screen while the app is resumed, so it doesn't notify. */
    @Volatile
    var visibleRoomId: String? = null
        set(value) {
            field = value
            value?.let { messageNotifier.clearRoom(it) }
        }

    /** The other rooms merged into the visible conversation (a linked contact's other networks). */
    @Volatile
    var visibleLinkedRoomIds: Set<String> = emptySet()
        set(value) {
            field = value
            value.forEach { messageNotifier.clearRoom(it) }
        }

    private val _roomRequests = Channel<String>(Channel.CONFLATED)

    /** Rooms something outside the UI (e.g. the call screen) wants opened. */
    val roomRequests: Flow<String> = _roomRequests.receiveAsFlow()

    fun requestOpenRoom(roomId: String) {
        _roomRequests.trySend(roomId)
    }

    private val _shareRequests = Channel<IncomingShare>(Channel.CONFLATED)

    /** Things shared into Nectar from other apps ("Share via"), waiting for a chat. */
    val shareRequests: Flow<IncomingShare> = _shareRequests.receiveAsFlow()

    fun requestShare(share: IncomingShare) {
        _shareRequests.trySend(share)
    }

    override fun onCreate() {
        super.onCreate()
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        PostQuantumTls.install()?.let { Log.w("Nectar", "Post-quantum TLS is off for app requests", it) }
        MatrixPlatform.init(this, debug = debuggable)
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
        messageNotifier = MessageNotifier(this)
        pushManager = PushManager(
            context = this,
            scope = appScope,
            sessions = sessionController,
            calls = callNotifier,
            messages = messageNotifier,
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
}
