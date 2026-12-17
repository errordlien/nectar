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
import app.nectar.share.IncomingShares
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme

class MainActivity : ComponentActivity() {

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
            handleShare(intent)
            askForNotifications()
        }
        setContent {
            LaunchedEffect(Unit) {
                controller.browserRequests.collect { openInBrowser(it) }
            }
            NectarTheme {
                NectarApp(controller)
            }
        }
    }

    // launchMode="singleTask": the OAuth redirect comes back to this instance.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOauthRedirect(intent)
        handleOpenRoom(intent)
        handleShare(intent)
    }

    /** "Share via" Nectar: copy what was shared and let the signed-in UI pick a chat. */
    private fun handleShare(intent: Intent?) {
        if (!IncomingShares.isShare(intent)) return
        val app = application as NectarApplication
        IncomingShares.parse(this, intent!!, app.appScope)?.let(app::requestShare)
        setIntent(Intent(this, MainActivity::class.java))
    }

    /** A tapped message notification: open that chat. */
    private fun handleOpenRoom(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_ROOM) return
        val roomId = intent.getStringExtra(EXTRA_ROOM_ID) ?: return
        (application as NectarApplication).requestOpenRoom(roomId)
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
    }
}
