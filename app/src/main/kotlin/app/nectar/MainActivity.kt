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
import app.nectar.lock.LockCurtain
import app.nectar.lock.LockGate
import app.nectar.lock.LockableActivity
import app.nectar.share.IncomingShares
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), LockableActivity {

    private val controller get() = (application as NectarApplication).sessionController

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
            handleShare(intent)
            askForNotifications()
        }
        val lock = (application as NectarApplication).appLock
        val curtain = LockCurtain(lock)
        setContent {
            LaunchedEffect(Unit) {
                controller.browserRequests.collect { openInBrowser(it) }
            }
            NectarTheme {
                LockGate(lock, curtain) { NectarApp(controller) }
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

    // launchMode="singleTask": the OAuth redirect comes back to this instance.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOauthRedirect(intent)
        handleOpenRoom(intent)
        handleOpenBridges(intent)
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
        (application as NectarApplication).requestOpenRoom(roomId)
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
        // As for a share: the app lock only decides once this screen has started.
        lifecycleScope.launch { withStarted { app.requestBridges(bridge) } }
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun handleOauthRedirect(intent: Intent?) {
        val uri = intent?.dataString
        if (intent?.action == Intent.ACTION_VIEW && OAuthClient.isCallback(uri)) {
            controller.onBrowserCallback(uri!!)
            // Don't hand the one-time code back to anything that reads getIntent() later.
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openInBrowser(url: String) {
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
        const val ACTION_OPEN_BRIDGES = "app.nectar.action.OPEN_BRIDGES"
        const val EXTRA_BRIDGE_ID = "app.nectar.extra.BRIDGE_ID"
        const val EXTRA_ALERT_TAG = "app.nectar.extra.ALERT_TAG"
    }
}
