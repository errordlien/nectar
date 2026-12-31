package app.nectar.desktop

import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.Accounts
import app.nectar.core.matrix.calls.CallNetwork
import app.nectar.core.matrix.calls.CallPage
import app.nectar.core.matrix.calls.CallPhase
import app.nectar.core.matrix.calls.CallReadiness
import app.nectar.core.matrix.calls.CallSignal
import app.nectar.core.matrix.calls.MatrixCallSession
import app.nectar.core.matrix.calls.RemoteInput
import app.nectar.core.matrix.calls.ScreenSharing
import app.nectar.core.matrix.calls.SharePage
import app.nectar.core.matrix.calls.ShareSource
import app.nectar.desktop.calls.CallPageServer
import app.nectar.desktop.calls.CallWebView
import app.nectar.desktop.calls.ScreenControl
import app.nectar.desktop.calls.ScreenTools
import app.nectar.desktop.calls.SharedThing
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The call this PC is in. */
data class DesktopCall(
    val roomId: String,
    /** The account that's in it. */
    val accountId: String,
    val roomName: String = "",
    val joined: Boolean = false,
    /** The call page, to show inside Nectar's window once it's there. */
    val view: CallWebView? = null,
    /** This PC can't show it inside Nectar, so it's in a browser window. */
    val inBrowser: Boolean = false,
    /** Drawing on shared screens and controlling them, once the call is open. */
    val sharing: ScreenSharing? = null,
) {
    fun isFor(accountId: String, roomId: String) = this.accountId == accountId && this.roomId == roomId
}

/** What Windows knows it by; null for a browser tab. */
internal fun ShareSource.thing(): SharedThing? = when (kind) {
    ShareSource.Kind.Screen -> id?.let { SharedThing(isWindow = false, it) }
    ShareSource.Kind.Window -> id?.let { SharedThing(isWindow = true, it) }
    else -> null
}

/** Something the user should be told about a call that didn't start. */
sealed interface CallProblem {
    val roomId: String

    data class Message(override val roomId: String, val text: String) : CallProblem

    /** Members can't join calls in this group, and you may change that. */
    data class NeedsPermission(override val roomId: String, val accountId: String, val video: Boolean) : CallProblem
}

/**
 * Matrix calls on the PC. The call page shows inside Nectar's window through
 * WebView2, the Edge engine that comes with Windows; it brings the camera,
 * microphone and screen picker. Where that's missing, the page opens in a
 * browser window instead: Edge without tabs or address bar.
 *
 * Also keeps track of who's ringing.
 */
class DesktopCalls(
    private val scope: CoroutineScope,
    private val accounts: Accounts,
    cacheDir: File,
) {
    private val viewDir = File(cacheDir, "call-view")

    // Its own profile: none of your browser's extensions, tabs or sign-ins.
    private val profileDir = File(cacheDir, "call-window")

    private val _current = MutableStateFlow<DesktopCall?>(null)
    val current: StateFlow<DesktopCall?> = _current.asStateFlow()

    private val _ringing = MutableStateFlow<CallSignal?>(null)
    /** The Matrix call ringing on this PC, if any. */
    val ringing: StateFlow<CallSignal?> = _ringing.asStateFlow()

    private val _problem = MutableStateFlow<CallProblem?>(null)
    val problem: StateFlow<CallProblem?> = _problem.asStateFlow()

    private val lock = Any()
    private var call: Job? = null
    private var live: MatrixCallSession? = null
    private var ringTimeout: Job? = null

    init {
        scope.launch {
            accounts.forEach { slot -> slot.session.collectLatest { it?.calls?.signals?.collect(::onSignal) } }
        }
        scope.launch {
            // Nothing of an account that's gone may go on.
            accounts.signedOut.collect { gone ->
                if (_ringing.value?.accountId == gone.userId) stopRinging()
                if (_current.value?.accountId == gone.userId) hangUp()
            }
        }
    }

    /** Starts the call in [roomId], or joins the one going on, as the account on screen or [accountId]. */
    fun start(roomId: String, video: Boolean, dark: Boolean, accountId: String? = accounts.current.value.userId) {
        val session = sessionOf(accountId) ?: return
        synchronized(lock) {
            if (call?.isActive == true) {
                if (_current.value?.isFor(session.userId, roomId) != true) {
                    _problem.value = CallProblem.Message(roomId, "You're already in a call. Hang up first.")
                }
                return
            }
            _problem.value = null
            _current.value = DesktopCall(roomId, session.userId)
            call = scope.launch(Dispatchers.IO) {
                try {
                    runCall(session, roomId, video, dark)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _problem.value = CallProblem.Message(roomId, "Couldn't start the call: ${e.message ?: e}")
                } finally {
                    synchronized(lock) { live = null }
                    _current.value = null
                }
            }
        }
    }

    private fun sessionOf(accountId: String?): MatrixSession? = accountId?.let(accounts::find)?.session?.value

    fun hangUp() {
        synchronized(lock) {
            val session = live
            if (session == null) call?.cancel() else session.hangUp()
        }
    }

    fun dismissProblem() {
        _problem.value = null
    }

    /** Opens the group's calls to every member, then calls. */
    fun allowAndStart(problem: CallProblem.NeedsPermission, dark: Boolean) {
        val session = sessionOf(problem.accountId) ?: return
        _problem.value = null
        scope.launch {
            try {
                session.matrixCalls.allowCalls(problem.roomId)
                start(problem.roomId, problem.video, dark, problem.accountId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _problem.value = CallProblem.Message(problem.roomId, "Couldn't change the group's settings: ${e.message ?: e}")
            }
        }
    }

    fun answer(ring: CallSignal, video: Boolean, dark: Boolean) {
        stopRinging()
        scope.launch {
            // Answering ends the call you're in, if it's another one.
            val previous = synchronized(lock) { call }
            if (previous?.isActive == true && _current.value?.isFor(ring.accountId, ring.roomId) != true) {
                hangUp()
                previous.join()
            }
            start(ring.roomId, video, dark, ring.accountId)
        }
    }

    fun decline(ring: CallSignal) {
        stopRinging()
        val session = sessionOf(ring.accountId) ?: return
        scope.launch {
            try {
                session.matrixCalls.decline(ring)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // It stopped ringing here; the caller just sees it time out.
            }
        }
    }

    private suspend fun runCall(session: MatrixSession, roomId: String, video: Boolean, dark: Boolean) {
        when (session.matrixCalls.readiness(roomId)) {
            CallReadiness.Ready -> Unit
            CallReadiness.CanAllow -> {
                _problem.value = CallProblem.NeedsPermission(roomId, session.userId, video)
                return
            }
            CallReadiness.NotSetUp -> error("your homeserver has no calling (LiveKit) set up yet.")
            CallReadiness.Bridged -> error("bridges can't carry calls. Use the network's own app.")
            CallReadiness.NotAllowed -> error("an admin of this group has to allow calls first.")
        }
        val finished = CompletableDeferred<Unit>()
        lateinit var widget: MatrixCallSession
        val server = CallPageServer(
            rewriteIndex = { CallPage.inject(it, listOf(CallPage.HTTP_HOST, CallPage.BRIDGE, SharePage.SHARER, SharePage.CHANNEL, SharePage.VIEWER)) },
            preferredPort = PORT,
            onMessage = { widget.fromPage(it) },
            // The window was closed without hanging up. The homeserver takes
            // us out of the call when our heartbeat stops.
            onGone = { finished.complete(Unit) },
        )
        server.use {
            widget = session.matrixCalls.open(roomId, video, server.pageUrl, dark, Locale.getDefault().toLanguageTag())
            widget.use {
                synchronized(lock) { live = widget }
                widget.sharing.canControl = { ScreenTools.isAvailable && it.thing() != null }
                _current.update { it?.copy(roomName = widget.roomName, sharing = widget.sharing) }
                coroutineScope {
                    launch(Dispatchers.IO) { obey(widget.sharing) }
                    launch { widget.run() }
                    launch { widget.toPage.collect(server::send) }
                    launch {
                        widget.events.collect { event ->
                            when (event) {
                                MatrixCallSession.Event.Joined -> _current.update { it?.copy(joined = true) }
                                MatrixCallSession.Event.HungUp -> Unit
                                MatrixCallSession.Event.Close -> finished.complete(Unit)
                            }
                        }
                    }
                    val view = openView(widget.url, onGone = { finished.complete(Unit) })
                    if (view != null) {
                        _current.update { it?.copy(view = view) }
                        try {
                            finished.await()
                        } finally {
                            _current.update { it?.copy(view = null) }
                            view.close()
                        }
                    } else {
                        _current.update { it?.copy(inBrowser = true) }
                        val window = openWindow(widget.url)
                        try {
                            finished.await()
                        } finally {
                            server.endCall()
                            withContext(NonCancellable) { closeWindow(window) }
                        }
                    }
                    coroutineContext.cancelChildren()
                }
            }
        }
    }

    /** Moves this PC's mouse and types for whoever you gave control. */
    private suspend fun obey(sharing: ScreenSharing) {
        var control: ScreenControl? = null
        try {
            sharing.control.collect { event ->
                when (event) {
                    is ScreenSharing.ControlEvent.Started -> {
                        control?.close()
                        control = event.source.thing()?.let { ScreenControl.open(it, onStopped = sharing::stopControl) }
                        if (control == null) sharing.stopControl()
                    }
                    is ScreenSharing.ControlEvent.Input -> control?.obey(event.input)
                    ScreenSharing.ControlEvent.Stopped -> {
                        control?.close()
                        control = null
                    }
                }
            }
        } finally {
            control?.close()
        }
    }

    private fun ScreenControl.obey(input: RemoteInput) = when (input) {
        is RemoteInput.Move -> move(input.x, input.y)
        is RemoteInput.Press -> press(input.button.ordinal, input.down, input.x, input.y)
        is RemoteInput.Wheel -> wheel(input.across, input.up, input.x, input.y)
        is RemoteInput.Key -> key(input.key, input.extended, input.down)
        is RemoteInput.Text -> type(input.text)
        RemoteInput.LetGo -> letGo()
    }

    /** Opens the page for showing inside Nectar; null when this PC can't. */
    private suspend fun openView(url: String, onGone: () -> Unit): CallWebView? {
        val started = CompletableDeferred<Boolean>()
        val view = CallWebView.open(url, viewDir) { event ->
            when (event) {
                CallWebView.Event.Ready -> started.complete(true)
                is CallWebView.Event.Failed -> started.complete(false)
                is CallWebView.Event.Gone -> {
                    started.complete(false)
                    onGone()
                }
                is CallWebView.Event.Link -> openLink(event.url)
            }
        } ?: return null
        val ready = try {
            withTimeoutOrNull(VIEW_START_MS) { started.await() } == true
        } catch (e: CancellationException) {
            view.close()
            throw e
        }
        if (ready) return view
        view.close()
        return null
    }

    private fun openLink(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        scope.launch(Dispatchers.IO) { runCatching { Desktop.getDesktop().browse(URI(url)) } }
    }

    /** Opens the call window; null when only the default browser would do, which we can't close. */
    private fun openWindow(url: String): Process? {
        val browser = findBrowser()
        if (browser == null) {
            if (!Desktop.isDesktopSupported()) error("no web browser found to show it in.")
            Desktop.getDesktop().browse(URI(url))
            return null
        }
        profileDir.mkdirs()
        return ProcessBuilder(
            browser.path,
            "--app=$url",
            "--user-data-dir=${profileDir.path}",
            "--window-size=1100,760",
            "--no-first-run",
            "--no-default-browser-check",
            // You pressed "call" in Nectar, not in this window; let it make sound.
            "--autoplay-policy=no-user-gesture-required",
        )
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    }

    /** The page closes itself; this is for when it's stuck. */
    private suspend fun closeWindow(window: Process?) {
        if (window == null) return delay(CLOSE_GRACE_MS)
        val deadline = System.currentTimeMillis() + CLOSE_GRACE_MS
        while (window.isAlive && System.currentTimeMillis() < deadline) delay(100)
        if (window.isAlive) {
            window.descendants().forEach { it.destroy() }
            window.destroy()
            if (!window.waitFor(1, TimeUnit.SECONDS)) window.destroyForcibly()
        }
    }

    private fun onSignal(signal: CallSignal) {
        // Bridged calls ring in their own Windows app, which can take them; Nectar can't.
        if (signal.network != CallNetwork.Matrix) return
        when (signal.phase) {
            CallPhase.Ringing -> {
                if (_current.value?.isFor(signal.accountId, signal.roomId) == true) return
                val ringFor = ((signal.expiresAtMillis ?: Long.MAX_VALUE) - System.currentTimeMillis()).coerceIn(0, RING_MS)
                if (ringFor == 0L) return
                _ringing.value = signal
                ringTimeout?.cancel()
                ringTimeout = scope.launch {
                    delay(ringFor)
                    if (_ringing.value?.eventId == signal.eventId) _ringing.value = null
                }
            }
            CallPhase.Ended, CallPhase.HandledElsewhere, CallPhase.Missed ->
                if (_ringing.value?.let { it.roomId == signal.roomId && it.accountId == signal.accountId } == true) stopRinging()
        }
    }

    private fun stopRinging() {
        ringTimeout?.cancel()
        _ringing.value = null
    }

    private companion object {
        /** Any fixed port nobody else is known for: Edge remembers microphone permission per address. */
        const val PORT = 47_823
        const val RING_MS = 60_000L
        const val CLOSE_GRACE_MS = 3_000L

        /** WebView2 takes a second or two, longer the first time on a slow PC. */
        const val VIEW_START_MS = 20_000L

        fun findBrowser(): File? {
            val candidates = if (isWindows) {
                val roots = listOf("ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA").mapNotNull(System::getenv)
                listOf("Microsoft\\Edge\\Application\\msedge.exe", "Google\\Chrome\\Application\\chrome.exe")
                    .flatMap { exe -> roots.map { File(it, exe) } }
            } else {
                val names = listOf("microsoft-edge", "google-chrome", "chromium", "chromium-browser")
                val path = System.getenv("PATH").orEmpty().split(File.pathSeparator)
                listOfNotNull(System.getenv("NECTAR_CALL_BROWSER")?.let(::File)) + names.flatMap { n -> path.map { File(it, n) } }
            }
            return candidates.firstOrNull { it.isFile }
        }
    }
}
