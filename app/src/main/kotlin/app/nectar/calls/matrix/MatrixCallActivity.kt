package app.nectar.calls.matrix

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.nectar.NectarApplication
import app.nectar.core.matrix.MatrixSession
import app.nectar.core.matrix.accounts.ChatKey
import app.nectar.core.matrix.calls.CallReadiness
import app.nectar.core.matrix.calls.MatrixCallSession
import app.nectar.core.matrix.calls.ScreenSharing
import app.nectar.prefs.AppPrefs
import app.nectar.prefs.ThemeMode
import app.nectar.ui.NectarTheme
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * An in-app Matrix call, start to finish. The call lasts as long as this
 * activity: leaving it shrinks it to picture-in-picture, and
 * [MatrixCallService] keeps it running behind other apps.
 */
class MatrixCallActivity : ComponentActivity(), CallWebView.Listener {

    private sealed interface Screen {
        data object Connecting : Screen
        class Call(val page: CallWebView) : Screen
        data class Problem(val text: String) : Screen
        data object AskToAllow : Screen
    }

    private val app get() = application as NectarApplication
    private val controller get() = app.matrixCalls

    private var screen by mutableStateOf<Screen>(Screen.Connecting)
    private lateinit var chat: ChatKey
    private var video = false

    private var running: Job? = null
    private var page: CallWebView? = null
    private var session: MatrixCallSession? = null
    private var capture: ScreenCapture? = null
    private lateinit var audio: CallAudio

    private var permissionAnswer: CompletableDeferred<Unit>? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionAnswer?.complete(Unit)
    }

    private var screenAnswer: CompletableDeferred<Pair<Int, Intent?>>? = null
    private val screenConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        screenAnswer?.complete(it.resultCode to it.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val room = intent.getStringExtra(EXTRA_CHAT)?.let(ChatKey::parse)
        // Recreated after Android killed the app: that call is over.
        if (room == null || savedInstanceState != null) return finish()
        chat = room
        video = intent.getBooleanExtra(EXTRA_VIDEO, false)
        audio = CallAudio(this) { devices -> page?.control("setAvailableAudioDevices($devices)") }
        showOverLockScreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = leaveScreen()
            },
        )
        setContent { NectarTheme { Content() } }
        start()
    }

    /** Tapping "return to call", or calling someone else while in a call. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val room = intent.getStringExtra(EXTRA_CHAT)?.let(ChatKey::parse) ?: return
        if (room == chat) {
            if (running?.isActive != true) start()
            return
        }
        val previous = running
        chat = room
        video = intent.getBooleanExtra(EXTRA_VIDEO, false)
        // Answering or placing another call ends this one.
        lifecycleScope.launch {
            hangUp()
            previous?.join()
            start()
        }
    }

    private fun start(allowFirst: Boolean = false) {
        screen = Screen.Connecting
        val room = chat
        running = lifecycleScope.launch {
            try {
                val finished = runCall(room, allowFirst)
                if (finished && chat == room) finishAndRemoveTask()
            } catch (e: TimeoutCancellationException) {
                screen = Screen.Problem("Nectar couldn't connect to your homeserver. Check your connection and try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                screen = Screen.Problem("The call couldn't start: ${e.message ?: e}")
            }
        }
    }

    /** Returns true when a call took place and ended, false when [screen] explains why not. */
    private suspend fun runCall(chat: ChatKey, allowFirst: Boolean): Boolean {
        if (!CallWebView.isSupported()) {
            screen = Screen.Problem("Calls need a newer Android System WebView. Update it in the Play Store, then try again.")
            return false
        }
        // Answered from a push, the app may still be starting.
        val matrix = app.accounts.awaitSession(chat.accountId, SESSION_WAIT_MS)
            ?: return problem("Nectar couldn't connect to your homeserver. Check your connection and try again.")
        if (allowFirst) matrix.matrixCalls.allowCalls(chat.roomId)
        when (matrix.matrixCalls.readiness(chat.roomId)) {
            CallReadiness.Ready -> Unit
            CallReadiness.CanAllow -> {
                screen = Screen.AskToAllow
                return false
            }
            CallReadiness.NotSetUp -> return problem("Your homeserver doesn't have calling set up yet. It needs a LiveKit server, which Honeycomb can run for you.")
            CallReadiness.Bridged -> return problem("This chat is on another network, and bridges can't carry calls. Use that network's own app.")
            CallReadiness.NotAllowed -> return problem("Only admins can join calls in this group. Ask one to allow calls for everyone.")
        }
        ask(listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA.takeIf { video }))
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            return problem("Nectar needs the microphone for calls. Allow it in Android's settings for Nectar, then try again.")
        }
        call(matrix, chat)
        return true
    }

    private fun problem(text: String): Boolean {
        screen = Screen.Problem(text)
        return false
    }

    private suspend fun call(matrix: MatrixSession, chat: ChatKey) {
        val finished = CompletableDeferred<Unit>()
        val session = matrix.matrixCalls.open(chat.roomId, video, CallWebView.PAGE_URL, isDark(), Locale.getDefault().toLanguageTag())
        val page = CallWebView(this, this)
        this.session = session
        this.page = page
        controller.onHangUp = {
            session.hangUp()
            // In case the page is stuck.
            lifecycleScope.launch {
                delay(HANG_UP_GRACE_MS)
                finished.complete(Unit)
            }
        }
        controller.update(ActiveCall(chat, session.roomName))
        try {
            MatrixCallService.run(this, ActiveCall(chat, session.roomName), sharing = false)
            audio.start()
            coroutineScope {
                launch { session.run() }
                launch { session.toPage.collect(page::send) }
                launch {
                    session.events.collect { event ->
                        when (event) {
                            MatrixCallSession.Event.Joined -> {
                                controller.update(controller.current.value?.copy(joined = true))
                                audio.announce()
                                allowPictureInPicture(true)
                            }
                            MatrixCallSession.Event.HungUp -> Unit
                            MatrixCallSession.Event.Close -> finished.complete(Unit)
                        }
                    }
                }
                launch { showDrawings(session.sharing) }
                // Signing out ends the call with the account.
                launch {
                    app.accounts.signedOut.first { it.userId == matrix.userId }
                    finished.complete(Unit)
                }
                screen = Screen.Call(page)
                page.loadUrl(session.url)
                pageFinished = finished
                finished.await()
                coroutineContext.cancelChildren()
            }
        } finally {
            pageFinished = null
            allowPictureInPicture(false)
            capture?.stop()
            capture = null
            audio.stop()
            controller.onHangUp = null
            controller.update(null)
            MatrixCallService.stop(this)
            this.page = null
            this.session = null
            screen = Screen.Connecting // Takes the page off the screen first.
            page.destroy()
            session.close()
        }
    }

    private var pageFinished: CompletableDeferred<Unit>? = null

    private fun hangUp() {
        controller.onHangUp?.invoke() ?: running?.cancel()
    }

    // --- What the page asks for ---

    override fun onWidgetMessage(message: String) {
        session?.fromPage(message)
    }

    override fun onPageEvent(event: String, id: String?) {
        when (event) {
            "audio-select" -> id?.toIntOrNull()?.let(audio::select)
            "audio-started" -> {
                audio.announce()
                audio.reapply()
            }
            "back" -> leaveScreen()
            "screen-start" -> lifecycleScope.launch { shareScreen() }
            "screen-ack" -> capture?.acknowledge()
            "screen-stop" -> {
                capture?.stop()
                sharingEnded()
            }
        }
    }

    override fun onMediaRequest(resources: List<String>, grant: (List<String>) -> Unit) {
        lifecycleScope.launch {
            val needed = resources.associateWith {
                if (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
            }
            val hadCamera = has(Manifest.permission.CAMERA)
            ask(needed.values.toList())
            if (!hadCamera && has(Manifest.permission.CAMERA)) {
                // So the camera keeps working behind other apps.
                refreshService(sharing = capture != null)
            }
            grant(needed.filterValues(::has).keys.toList())
        }
    }

    override fun onCrashed() {
        Toast.makeText(this, "The call stopped unexpectedly.", Toast.LENGTH_LONG).show()
        pageFinished?.complete(Unit)
    }

    // --- Screen sharing ---

    private suspend fun shareScreen() {
        val page = page ?: return
        val manager = getSystemService(MediaProjectionManager::class.java)
        val answer = CompletableDeferred<Pair<Int, Intent?>>()
        screenAnswer = answer
        screenConsent.launch(manager.createScreenCaptureIntent())
        val (result, data) = answer.await()
        // Android wants the service declared as screen sharing before it hands over the screen.
        val projection = if (result == RESULT_OK && data != null && refreshService(sharing = true)) {
            runCatching { manager.getMediaProjection(result, data) }.getOrNull()
        } else {
            null
        }
        if (projection == null || this.page !== page) {
            projection?.stop()
            page.send(nectar("screen-denied"))
            if (this.page === page && result == RESULT_OK) refreshService(sharing = false)
            return
        }
        val capture = ScreenCapture(
            context = this,
            projection = projection,
            onFrame = page::sendFrame,
            onStopped = {
                page.send(nectar("screen-ended"))
                sharingEnded()
            },
        )
        this.capture = capture
        val (width, height) = try {
            capture.start()
        } catch (_: RuntimeException) {
            capture.stop()
            page.send(nectar("screen-denied"))
            sharingEnded()
            return
        }
        controller.update(controller.current.value?.copy(sharingScreen = true))
        page.send(JSONObject().put("nectar", "screen-started").put("width", width).put("height", height).toString())
    }

    /** Others may draw on the screen you share; this puts it over whatever app you're showing. */
    private suspend fun showDrawings(sharing: ScreenSharing) {
        val drawings = SharedDrawings(this)
        try {
            sharing.strokes.collect { drawings.show(it, controller.current.value?.roomName.orEmpty()) }
        } finally {
            drawings.close()
        }
    }

    private fun sharingEnded() {
        if (capture == null) return
        capture = null
        controller.update(controller.current.value?.copy(sharingScreen = false))
        lifecycleScope.launch { refreshService(sharing = false) }
    }

    /** Updates the ongoing-call notification and what the service may use. False if Android refuses. */
    private suspend fun refreshService(sharing: Boolean): Boolean {
        val call = controller.current.value ?: return false
        return try {
            MatrixCallService.run(this, call, sharing)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun nectar(event: String) = JSONObject().put("nectar", event).toString()

    // --- Leaving and coming back ---

    /** Back, or the page's own back button: the call goes on in a small window. */
    private fun leaveScreen() {
        if (running?.isActive != true || page == null) {
            running?.cancel()
            finishAndRemoveTask()
            return
        }
        if (!enterPictureInPicture()) moveTaskToBack(true)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ does this by itself, with a smoother animation. Asking
        // for a permission or the screen also lands here: that isn't leaving.
        val asking = permissionAnswer?.isActive == true || screenAnswer?.isActive == true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && controller.current.value?.joined == true && !asking) enterPictureInPicture()
    }

    private fun enterPictureInPicture(): Boolean {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(PIP_SHAPE).build())
        } catch (_: IllegalStateException) {
            false // Turned off for Nectar in Android's settings.
        }
    }

    private fun allowPictureInPicture(allowed: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(PIP_SHAPE).setAutoEnterEnabled(allowed).build())
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            page?.control("enablePip()")
        } else {
            page?.control("disablePip()")
            // Closed with its X rather than opened up again. Hang up, so the
            // microphone is never live without a trace of the call on screen.
            if (lifecycle.currentState == Lifecycle.State.CREATED) hangUp()
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
    }

    // --- Small things ---

    private fun has(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun ask(wanted: List<String>) {
        // One question at a time; a second request waits for the first.
        permissionAnswer?.await()
        val missing = wanted.filterNot(::has)
        if (missing.isEmpty()) return
        val answer = CompletableDeferred<Unit>()
        permissionAnswer = answer
        permissions.launch(missing.toTypedArray())
        answer.await()
    }

    private fun isDark(): Boolean = when (AppPrefs.get(this).state.value.theme) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.System -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    @Composable
    private fun Content() {
        Surface(Modifier.fillMaxSize()) {
            when (val s = screen) {
                Screen.Connecting -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                // Element Call keeps clear of the system bars given the space here.
                is Screen.Call -> AndroidView(factory = { s.page }, modifier = Modifier.fillMaxSize().safeDrawingPadding())
                is Screen.Problem -> Message(s.text) {
                    Button(onClick = { start() }) { Text("Try again") }
                    OutlinedButton(onClick = ::finishAndRemoveTask) { Text("Close") }
                }
                Screen.AskToAllow -> Message(
                    "This group only lets admins join calls. You can open them to every member. Nothing else about the group changes.",
                ) {
                    Button(onClick = { start(allowFirst = true) }) { Text("Allow and call") }
                    OutlinedButton(onClick = ::finishAndRemoveTask) { Text("Cancel") }
                }
            }
        }
    }

    companion object {
        internal const val EXTRA_CHAT = "chat"
        internal const val EXTRA_VIDEO = "video"

        private const val SESSION_WAIT_MS = 20_000L
        private const val HANG_UP_GRACE_MS = 3_000L
        private val PIP_SHAPE = Rational(3, 5)
    }
}

@Composable
private fun Message(text: String, buttons: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        buttons()
    }
}
