package app.nectar.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.MatrixSessionManager
import app.nectar.core.matrix.SessionController
import app.nectar.core.matrix.accounts.AccountSlot
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.net.PostQuantumTls
import app.nectar.core.matrix.profiles.ProfileSwitcher
import app.nectar.core.matrix.settings.syncSettings
import app.nectar.desktop.ui.CallProblemDialog
import app.nectar.desktop.ui.IncomingCallWindow
import app.nectar.desktop.ui.LocalDesktopCalls
import app.nectar.desktop.ui.LocalUpdates
import app.nectar.desktop.ui.MissingSdkScreen
import app.nectar.desktop.ui.NectarDesktopApp
import app.nectar.desktop.ui.OpenVideo
import app.nectar.desktop.ui.ShareWindows
import app.nectar.desktop.ui.ShortcutRouter
import app.nectar.desktop.ui.NectarTheme
import java.awt.Desktop
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

fun main() {
    DesktopPlatform.locateNativeLibrary()
    if (!DesktopPlatform.nativeLibraryPresent()) {
        // Running from source without the SDK library: explain rather than crash in JNA.
        application {
            Window(onCloseRequest = ::exitApplication, title = "Nectar", icon = painterResource("nectar.png")) {
                NectarTheme { MissingSdkScreen() }
            }
        }
        return
    }

    val dirs = AppDirs.forCurrentUser()
    DesktopPlatform.init(dirs, debug = System.getenv("NECTAR_DEBUG") == "1")
    PostQuantumTls.install()?.let { System.err.println("Post-quantum TLS is off for app requests: $it") }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var accounts: Accounts
    // Only the sign-in screen on show can have sent the browser there.
    val redirect = LoopbackRedirect { url -> accounts.current.value.controller.onBrowserCallback(url) }
    accounts = Accounts(
        scope = scope,
        saved = DesktopSessionStore.savedSlots(dirs.data),
        lastCurrent = DesktopPrefs.currentAccount,
        rememberCurrent = { DesktopPrefs.currentAccount = it },
    ) { slotId, mayUse ->
        val session = MutableStateFlow<MatrixSession?>(null)
        val controller = SessionController(
            sessionManager = MatrixSessionManager(
                filesDir = dirs.data,
                cacheDir = dirs.cache,
                oauthConfiguration = redirect.oauthConfiguration(),
                ssoRedirectUri = redirect.ssoRedirectUri,
                sessionStore = DesktopSessionStore(dirs.data, slotId),
                deviceName = if (isWindows) "Nectar Windows" else "Nectar Desktop",
                // The SDK names the index's folders after room ids, whose ":" Windows doesn't allow.
                searchIndexOnDisk = !isWindows,
            ),
            scope = scope,
            scheduledDir = dirs.scheduled,
            deviceScheduler = DesktopDeviceScheduler(scope, session),
            mayUse = mayUse,
        )
        scope.launch { controller.session.collect { session.value = it } }
        AccountSlot(slotId, controller)
    }
    scope.launch {
        accounts.forEach { slot ->
            slot.controller.browserRequests.collect { url ->
                val opened = runCatching {
                    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                        error("no browser")
                    }
                    Desktop.getDesktop().browse(URI(url))
                }.isSuccess
                if (!opened) slot.controller.onBrowserUnavailable()
            }
        }
    }
    val profiles = ProfileSwitcher(accounts, DesktopPrefs::pendingProfile, DesktopPrefs::setPendingProfile)
    scope.launch { profiles.nameNewAccounts() }
    scope.launch { accounts.syncSettings(DesktopPrefsSync(scope), File(dirs.data, "synced-settings.json")) }
    val notifier = DesktopNotifier(scope, accounts, profiles, dirs.data)
    val calls = DesktopCalls(scope, accounts, dirs.cache)
    val updates = DesktopUpdates.create(scope, dirs, notifier, calls)

    application {
        var visible by remember { mutableStateOf(true) }
        var bringToFront by remember { mutableStateOf(false) }
        val trayState = rememberTrayState()
        val icon = painterResource("nectar.png")
        val windowState = rememberWindowState(size = DpSize(1180.dp, 780.dp), position = WindowPosition.PlatformDefault)

        LaunchedEffect(Unit) { notifier.attach(trayState) }

        fun quit() {
            calls.hangUp()
            redirect.close()
            OpenVideo.closeAll()
            exitApplication()
        }
        // The installer waits for Nectar to close, then opens the new version.
        LaunchedEffect(Unit) { updates?.quitRequests?.collect { quit() } }

        // Stays in the tray when the window is closed, so messages still notify
        // and send-later messages held on this PC still go out.
        Tray(
            icon = icon,
            state = trayState,
            tooltip = "Nectar",
            // Fires for a click on a pop-up too (Windows can't tell them apart),
            // so it also opens the chat that last notified.
            onAction = {
                visible = true
                notifier.onTrayAction()
                bringToFront = true
            },
            menu = {
                Item("Open Nectar", onClick = { visible = true; bringToFront = true })
                Item("Send a test notification", onClick = { notifier.sendTest() })
                Separator()
                Item("Quit", onClick = ::quit)
            },
        )

        val shortcuts = remember { ShortcutRouter() }
        Window(
            onCloseRequest = { visible = false },
            visible = visible,
            onPreviewKeyEvent = { shortcuts.handle(it) },
            state = windowState,
            title = "Nectar",
            icon = icon,
        ) {
            LaunchedEffect(bringToFront) {
                if (bringToFront) {
                    if (window.state == java.awt.Frame.ICONIFIED) window.state = java.awt.Frame.NORMAL
                    window.toFront()
                    window.requestFocus()
                    bringToFront = false
                }
            }
            DisposableEffect(window) {
                val listener = object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) { notifier.windowFocused = true }
                    override fun windowLostFocus(e: WindowEvent?) { notifier.windowFocused = false }
                }
                window.addWindowFocusListener(listener)
                onDispose { window.removeWindowFocusListener(listener) }
            }
            NectarTheme {
                CompositionLocalProvider(LocalDesktopCalls provides calls, LocalUpdates provides updates) {
                    NectarDesktopApp(
                        accounts = accounts,
                        profiles = profiles,
                        shortcuts = shortcuts,
                        onVisibleChatsChanged = { notifier.visibleChats = it },
                        openRequests = notifier.openRequests,
                        onOpenRequestHandled = notifier::consumeOpenRequest,
                        onOpenChat = notifier::openChat,
                        notificationsSupported = notifier.supported,
                        onTestNotification = notifier::sendTest,
                    )
                    CallProblemDialog(calls)
                }
            }
        }
        // Its own window, so it shows while Nectar is in the tray.
        IncomingCallWindow(calls, icon, onAnswered = { chat ->
            // The call shows in its chat.
            notifier.openChat(chat)
            visible = true
            bringToFront = true
        })
        ShareWindows(calls, icon)
    }
}
