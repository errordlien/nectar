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
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.net.PostQuantumTls
import app.nectar.core.matrix.profiles.ProfileSwitcher
import app.nectar.core.matrix.settings.syncSettings
import app.nectar.lock.AppLock
import app.nectar.lock.LockableActivity
import app.nectar.prefs.AppPrefs
import app.nectar.prefs.PrefsSync
import app.nectar.push.BridgeAlertNotifier
import app.nectar.push.GooglePush
import app.nectar.push.MessageNotifier
import app.nectar.push.PushManager
import app.nectar.push.VerificationNotifier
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Something outside the UI (a notification, a shortcut, a share) wants a
 * screen of [accountId] opened. Waits until that account is the one on screen.
 * Not data classes: tapping the same notification again is a new request.
 */
sealed interface OpenRequest {
    /** Null for whichever account is on screen. */
    val accountId: String?

    /** The profile to open it in; null for whichever is on screen. */
    val profileId: String? get() = null
}

class RoomRequest(val chat: ChatKey, override val profileId: String? = null) : OpenRequest {
    override val accountId get() = chat.accountId
}

/** Settings > Bridges. [signInTo] is a bridge id to start signing in to. */
class BridgesRequest(override val accountId: String?, val signInTo: String?) : OpenRequest

class ShareRequest(override val accountId: String?, val share: IncomingShare, override val profileId: String? = null) : OpenRequest

class NectarApplication : Application() {

    /** Lives as long as the process; owns work that must outlive any screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Manual DI for now; swap for Metro/Hilt once there's more than one graph node.
    /** Every signed-in account; all of them stay connected. */
    lateinit var accounts: Accounts
        private set

    /** The profiles of all those accounts, and which one is on screen. */
    lateinit var profiles: ProfileSwitcher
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

    private fun contactsState(accountId: String) =
        if (::accounts.isInitialized) accounts.find(accountId)?.session?.value?.contacts?.state?.value else null

    val callRedirector = CallRedirector(
        // A bridged caller merged with a Matrix account can be called back there.
        matrixCallBack = ContactsCallBack(::contactsState),
        contacts = ::contactsState,
    )

    /** True for an account that isn't signed in any more: an old notification. False while accounts are still starting. */
    fun isSignedOut(accountId: String): Boolean =
        accounts.find(accountId) == null && accounts.slots.value.none { it.state.value is AppState.Loading }

    /** Chat notifications from push. */
    lateinit var messageNotifier: MessageNotifier
        private set

    /** Notifications for bridges that signed you out or stopped. */
    lateinit var bridgeAlerts: BridgeAlertNotifier
        private set

    /** Notifications for devices that ask to be verified. */
    lateinit var verificationNotifier: VerificationNotifier
        private set

    /** Whether one of Nectar's main screens is showing. */
    private val inFront = MutableStateFlow(false)

    private fun clearNotifications(chat: ChatKey) {
        messageNotifier.clearRoom(chat)
        bridgeAlerts.clearRoom(chat)
    }

    /** Push registration (Google or UnifiedPush) and push handling. */
    lateinit var pushManager: PushManager
        private set

    /** Hides Nectar's screens until the phone's owner unlocks them, if they turned that on. */
    lateinit var appLock: AppLock
        private set

    /** The conversation on screen while the app is resumed, so it doesn't notify. */
    @Volatile
    var visibleChat: ChatKey? = null
        set(value) {
            // Coming back locked, the chat resumes for a moment before the lock screen takes its place.
            field = value.takeUnless { appLock.locked.value }
            field?.let { clearNotifications(it) }
        }

    /** The other rooms merged into the visible conversation (a linked contact's other networks). */
    @Volatile
    var visibleLinkedChats: Set<ChatKey> = emptySet()
        set(value) {
            field = if (appLock.locked.value) emptySet() else value
            field.forEach { clearNotifications(it) }
        }

    private val _requests = MutableStateFlow<OpenRequest?>(null)

    /** What this profile's screens have been asked to open. Say so with [requestTaken] once it's open. */
    fun requestsFor(accountId: String, profileId: String): Flow<OpenRequest> = _requests.filterNotNull()
        .filter { (it.accountId == null || it.accountId == accountId) && (it.profileId == null || it.profileId == profileId) }

    fun requestTaken(request: OpenRequest) {
        _requests.compareAndSet(request, null)
    }

    private var pendingRequest: Job? = null

    /** Puts the request's account on screen, then the request. The newest one wins. */
    private fun request(make: suspend () -> OpenRequest?) {
        pendingRequest?.cancel()
        pendingRequest = appScope.launch {
            val request = make() ?: return@launch
            request.accountId?.let { id -> accounts.await(id)?.let { accounts.select(it.id) } }
            // A share nobody will pick up any more leaves its copies behind.
            (_requests.value as? ShareRequest)?.share?.discard()
            _requests.value = request
        }
    }

    /** Opens a chat. Without [accountId], in whichever account has it. */
    fun requestOpenRoom(roomId: String, accountId: String?) = request {
        val account = accountId?.ifEmpty { null } ?: accounts.whoHas(roomId)?.userId
        account?.let { ChatKey(it, roomId) }?.let { RoomRequest(it, profiles.reveal(it)) }
    }

    /**
     * Opens the bridges, and starts signing in to [signInTo] if it's not null.
     * Waits for the app lock, as a share does: a sign-in started behind it would be lost.
     */
    fun requestBridges(signInTo: String?, accountId: String?) = request {
        appLock.locked.first { !it }
        BridgesRequest(accountId, signInTo)
    }

    /** Puts [accountId] on screen, wherever it was. */
    fun showAccount(accountId: String) {
        appScope.launch { accounts.await(accountId)?.let { accounts.select(it.id) } }
    }

    /**
     * Something shared into Nectar from another app ("Share via").
     * Waits for the app lock. What's behind the lock screen is about to leave the screen,
     * and would take the share with it: a share's files are only remembered, not saved.
     */
    fun requestShare(share: IncomingShare) = request {
        appLock.locked.first { !it }
        // Without a chat picked in the share sheet, the account on screen offers its own.
        val chat = share.roomId?.let { roomId -> accounts.whoHas(roomId)?.userId?.let { ChatKey(it, roomId) } }
        ShareRequest(chat?.accountId, share, chat?.let { profiles.reveal(it) })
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
        val saved = getSharedPreferences("accounts", MODE_PRIVATE)
        accounts = Accounts(
            scope = appScope,
            saved = KeystoreSessionStore.savedSlots(this),
            lastCurrent = saved.getString(KEY_CURRENT_ACCOUNT, null),
            rememberCurrent = { saved.edit().putString(KEY_CURRENT_ACCOUNT, it).apply() },
        ) { slotId, mayUse ->
            val controller = SessionController(
                sessionManager = MatrixSessionManager(
                    filesDir = filesDir,
                    cacheDir = cacheDir,
                    oauthConfiguration = OAuthClient.configuration,
                    ssoRedirectUri = OAuthClient.SSO_REDIRECT_URI,
                    sessionStore = KeystoreSessionStore(this, slotId),
                    deviceName = "Nectar Android",
                ),
                scope = appScope,
                scheduledDir = File(filesDir, "scheduled"),
                deviceScheduler = deviceScheduler,
                mayUse = mayUse,
            )
            AccountSlot(slotId, controller)
        }
        profiles = ProfileSwitcher(
            accounts,
            loadPending = { saved.getString("name:$it", null) },
            savePending = { slotId, pending -> saved.edit().putString("name:$slotId", pending).apply() },
        )
        appScope.launch { profiles.nameNewAccounts() }
        appScope.launch(Dispatchers.Default) { accounts.syncSettings(PrefsSync(prefs, appScope), File(filesDir, "synced-settings.json")) }
        matrixCalls = MatrixCallController(appScope, accounts)
        callNotifier = CallNotifier(this, appScope, isInCall = { matrixCalls.current.value?.chat == it })
        messageNotifier = MessageNotifier(this, hideContent = { prefs.state.value.hidesNotificationText(appLock.isClosed) })
        bridgeAlerts = BridgeAlertNotifier(this)
        verificationNotifier = VerificationNotifier(this, accounts, inFront)
        appScope.launch { verificationNotifier.watch() }
        pushManager = PushManager(
            context = this,
            scope = appScope,
            accounts = accounts,
            calls = callNotifier,
            messages = messageNotifier,
            bridgeAlerts = bridgeAlerts,
            profileOf = profiles::labelFor,
            isChatVisible = { it == visibleChat || it in visibleLinkedChats },
        )
        appScope.launch {
            accounts.forEach { slot ->
                slot.session.collectLatest { session -> session?.calls?.signals?.collect { callNotifier.onSignal(it) } }
            }
        }
        appScope.launch {
            // Joined from the chat rather than the notification: stop ringing all the same.
            matrixCalls.current.map { it?.chat }.distinctUntilChanged().filterNotNull().collect {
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
            accounts.anySignedIn.collect { appLock.signedOut = it == false }
        }
        appScope.launch {
            accounts.signedOut.collect { gone ->
                // Nothing of it may keep ringing or showing. The app icon's long-press menu
                // and the share sheet fill up again from the accounts that are left.
                callNotifier.forget(gone.userId)
                pushManager.onSignedOut(gone)
                ChatShortcuts.clearRecent(this@NectarApplication)
                ShareHistory.get(this@NectarApplication).clear()
                if (accounts.slots.value.none { it.userId != null }) AutoTranslateRooms.clear(this@NectarApplication)
            }
        }
        appScope.launch {
            accounts.forEach { slot ->
                slot.controller.push.filterNotNull().collect { push ->
                    pushManager.onSignedIn(slot)
                    pushManager.watchSync(slot, push)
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
                if (activity is MainActivity) inFront.value = true
                if (activity !is LockableActivity) return
                lockTimer?.cancel()
                appLock.onStarted()
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity is LockableActivity) appLock.onResumed()
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity && !activity.isChangingConfigurations) inFront.value = false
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

    private companion object {
        const val KEY_CURRENT_ACCOUNT = "current"
    }
}
