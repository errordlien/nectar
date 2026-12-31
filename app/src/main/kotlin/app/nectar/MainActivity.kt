package app.nectar

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.LaunchedEffect
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import app.nectar.core.matrix.SessionController
import app.nectar.lock.LockCurtain
import app.nectar.lock.LockGate
import app.nectar.lock.LockableActivity
import app.nectar.share.IncomingShares
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme
import app.nectar.ui.conversation.PhoneCameraService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), LockableActivity {

    private val accounts get() = (application as NectarApplication).accounts

    // Calls and message notifications need it (Android 13+). Denying is fine; nothing will notify.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation the launching intent is redelivered; it was handled already.
        if (savedInstanceState == null) {
            handleOauthRedirect(intent)
            handleOpenRoom(intent)
            handleOpenBridges(intent)
            handleOpenVerification(intent)
            handleShare(intent)
            askForNotifications()
        }
        val lock = (application as NectarApplication).appLock
        val curtain = LockCurtain(lock)
        setContent {
            LaunchedEffect(Unit) {
                accounts.forEach { slot -> slot.controller.browserRequests.collect { openInBrowser(it, slot.controller) } }
            }
            NectarTheme {
                LockGate(lock, curtain) { NectarApp(accounts, (application as NectarApplication).profiles) }
            }
        }
        curtain.attach(findViewById(android.R.id.content))
    }

    /** Every picker and permission page goes through here; the app lock lets you come back from those. */
    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        // Plain startActivity() ends up here too, with a negative code.
        if (requestCode >= 0) (application as NectarApplication).appLock.onLaunchForResult()
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onStart() {
        super.onStart()
        // Back from the camera, so its "Back to Nectar" banner has done its job.
        PhoneCameraService.stop(this)
    }

    // launchMode="singleTask": the OAuth redirect comes back to this instance.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOauthRedirect(intent)
        handleOpenRoom(intent)
        handleOpenBridges(intent)
        handleOpenVerification(intent)
        handleShare(intent)
    }

    /** "Share via" Nectar: copy what was shared and let the signed-in UI pick a chat. */
    private fun handleShare(intent: Intent?) {
        if (!IncomingShares.isShare(intent)) return
        val app = application as NectarApplication
        IncomingShares.parse(this, intent!!, app.appScope)?.let { share ->
            // Coming from the background, the app lock only decides once this screen has started.
            lifecycleScope.launch { withStarted { app.requestShare(share) } }
        }
        setIntent(Intent(this, MainActivity::class.java))
    }

    /** A tapped message notification: open that chat. */
    private fun handleOpenRoom(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_ROOM) return
        val roomId = intent.getStringExtra(EXTRA_ROOM_ID) ?: return
        (application as NectarApplication).requestOpenRoom(roomId, intent.getStringExtra(EXTRA_ACCOUNT_ID))
        setIntent(Intent(this, MainActivity::class.java))
    }

    /** A tapped bridge alert: open the bridges, ready to sign in again. */
    private fun handleOpenBridges(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_BRIDGES) return
        // Reopened from the recent apps: Android delivers the old tap again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val app = application as NectarApplication
        intent.getStringExtra(EXTRA_ALERT_TAG)?.let(app.bridgeAlerts::clear)
        val bridge = intent.getStringExtra(EXTRA_BRIDGE_ID)
        val account = intent.getStringExtra(EXTRA_ACCOUNT_ID)
        // As for a share: the app lock only decides once this screen has started.
        lifecycleScope.launch { withStarted { app.requestBridges(bridge, account) } }
        setIntent(Intent(this, MainActivity::class.java))
    }

    /** A tapped verification request: it's on screen as soon as its account is. */
    private fun handleOpenVerification(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_VERIFICATION) return
        intent.getStringExtra(EXTRA_ACCOUNT_ID)?.let((application as NectarApplication)::showAccount)
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun handleOauthRedirect(intent: Intent?) {
        val uri = intent?.dataString
        if (intent?.action == Intent.ACTION_VIEW && OAuthClient.isCallback(uri)) {
            // Only the sign-in screen on show can have sent the browser there.
            accounts.current.value.controller.onBrowserCallback(uri!!)
            // Don't hand the one-time code back to anything that reads getIntent() later.
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openInBrowser(url: String, controller: SessionController) {
        try {
            CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
                .launchUrl(this, url.toUri())
        } catch (_: ActivityNotFoundException) {
            controller.onBrowserUnavailable()
        }
    }

    companion object {
        const val ACTION_OPEN_ROOM = "app.nectar.action.OPEN_ROOM"
        const val EXTRA_ROOM_ID = "app.nectar.extra.ROOM_ID"

        /** Whose chat (or bridge) it is: a Matrix user id. Without it, any account that has it. */
        const val EXTRA_ACCOUNT_ID = "app.nectar.extra.ACCOUNT_ID"
        const val ACTION_OPEN_VERIFICATION = "app.nectar.action.OPEN_VERIFICATION"
        const val ACTION_OPEN_BRIDGES = "app.nectar.action.OPEN_BRIDGES"
        const val EXTRA_BRIDGE_ID = "app.nectar.extra.BRIDGE_ID"
        const val EXTRA_ALERT_TAG = "app.nectar.extra.ALERT_TAG"
    }
}
