package app.nectar

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.LaunchedEffect
import androidx.core.net.toUri
import app.nectar.ui.NectarApp
import app.nectar.ui.NectarTheme

class MainActivity : ComponentActivity() {

    private val controller get() = (application as NectarApplication).sessionController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation the launching intent is redelivered; it was handled already.
        if (savedInstanceState == null) handleOauthRedirect(intent)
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
    }

    private fun handleOauthRedirect(intent: Intent?) {
        val uri = intent?.dataString
        if (intent?.action == Intent.ACTION_VIEW && OAuthClient.isCallback(uri)) {
            controller.onOauthCallback(uri!!)
            // Don't hand the one-time code back to anything that reads getIntent() later.
            setIntent(Intent(this, MainActivity::class.java))
        }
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
}
