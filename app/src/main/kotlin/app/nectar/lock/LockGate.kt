package app.nectar.lock

import android.app.KeyguardManager
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nectar.prefs.AppPrefs

/**
 * Keeps the last thing on screen from showing for a frame when Nectar comes
 * back locked: nothing is drawn until the lock screen is what would be drawn.
 */
class LockCurtain(private val lock: AppLock) {
    internal var lockScreenShown = false

    fun attach(content: View) {
        content.viewTreeObserver.addOnPreDrawListener { !lock.locked.value || lockScreenShown }
    }
}

/**
 * Shows [content], or the lock screen in its place. The content is taken off
 * the screen rather than covered, because its dialogs, sheets and pictures are
 * windows of their own that would sit on top of a cover. What it saves for a
 * rotation (open chat, scroll position, draft) comes back after unlocking, and
 * a chat asked for by a notification or a share waits until then.
 */
@Composable
fun LockGate(lock: AppLock, curtain: LockCurtain, content: @Composable () -> Unit) {
    val locked by lock.locked.collectAsState()
    val saved = rememberSaveableStateHolder()
    ScreenPrivacy()
    if (locked) LockScreen(lock) else saved.SaveableStateProvider("content", content)
    SideEffect { curtain.lockScreenShown = locked }
}

/** Keeps chats out of the recent apps preview, and out of screenshots if asked to. */
@Composable
fun ScreenPrivacy() {
    val activity = LocalActivity.current ?: return
    val prefs by AppPrefs.get(activity).state.collectAsStateWithLifecycle()
    // Android 13 can hide just the preview. Before that, only blocking screenshots too does it.
    val canHidePreview = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val secure = prefs.screenSecurity || (prefs.appLock && !canHidePreview)
    DisposableEffect(activity, secure) {
        if (secure) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose { }
    }
    DisposableEffect(activity, prefs.appLock) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(!prefs.appLock)
        onDispose { }
    }
}

@Composable
fun LockScreen(lock: AppLock) {
    val context = LocalContext.current
    val authenticator = rememberAuthenticator(onSuccess = lock::unlock)
    fun ask() {
        // Taking the screen lock off the phone needs its PIN, so whoever did that could have unlocked Nectar.
        if (!authenticator.ask("Unlock Nectar")) lock.unlock()
    }
    LifecycleResumeEffect(lock) {
        // Behind the phone's own lock screen: wait until that's gone.
        val phoneLocked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!phoneLocked && lock.takePrompt()) ask()
        onPauseOrDispose { }
    }
    // Rotated while the prompt was up. Runs before the authenticator's own clean-up cancels it.
    DisposableEffect(lock) { onDispose { if (authenticator.isAsking) lock.promptAgain() } }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Text("Nectar is locked", style = MaterialTheme.typography.headlineSmall)
            Button(onClick = ::ask) { Text("Unlock") }
        }
    }
}
