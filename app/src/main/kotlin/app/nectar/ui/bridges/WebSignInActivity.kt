package app.nectar.ui.bridges

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import app.nectar.core.matrix.honeycomb.CookieCollector
import app.nectar.core.matrix.honeycomb.CookieField
import app.nectar.core.matrix.honeycomb.CookieSource
import app.nectar.ui.NectarTheme
import org.json.JSONArray
import org.json.JSONObject

/**
 * Signs in to a network's own website inside Nectar and hands the bridge
 * the cookies it asked for, so nobody has to copy cookies from a desktop
 * browser. The page is the real site (Messenger, Instagram, LinkedIn); Nectar
 * only reads the cookies, the localStorage keys and request headers the
 * bridge's cookie step names, and only for its domains.
 *
 * Returns the step's field values once every required one is filled.
 */
class WebSignInActivity : ComponentActivity() {

    private lateinit var collector: CookieCollector
    private lateinit var stepUrl: String
    private var webView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var finishing = false
    private var progress by mutableStateOf(0)
    private var status by mutableStateOf("")

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stepUrl = intent.getStringExtra(EXTRA_URL) ?: return finish()
        val fields = parseFields(intent.getStringExtra(EXTRA_FIELDS) ?: "[]")
        collector = CookieCollector(fields)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Sign in"
        if (savedInstanceState == null) {
            // A fresh sign-in: old sessions in Nectar's web views would log
            // the bridge in as whoever used them last.
            CookieManager.getInstance().removeAllCookies(null)
        }
        setContent {
            NectarTheme {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(title)
                                    if (status.isNotEmpty()) Text(status, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                                }
                            },
                            navigationIcon = { IconButton(onClick = { finish() }) { Icon(Icons.Filled.Close, "Cancel") } },
                            actions = { TextButton(onClick = ::reload) { Text("Reload") } },
                        )
                    },
                ) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize()) {
                        if (progress in 1..99) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth())
                        AndroidView(factory = ::createWebView, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(context: Context): WebView = WebView(context).apply {
        webView = this
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        intent.getStringExtra(EXTRA_USER_AGENT)?.let { settings.userAgentString = it }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // Only reads the headers the bridge asked for; the request goes on unchanged.
                synchronized(collector) { collector.addRequest(request.url.toString(), request.requestHeaders) }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) = check()
        }
        webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                this@WebSignInActivity.progress = newProgress
            }
        }
        loadUrl(stepUrl)
        poll()
    }

    private fun reload() {
        webView?.loadUrl(stepUrl)
    }

    private fun poll() {
        handler.postDelayed({
            if (!isFinishing) {
                check()
                poll()
            }
        }, POLL_MS)
    }

    private fun check() {
        if (finishing) return
        val cm = CookieManager.getInstance()
        synchronized(collector) { for (u in collector.cookieUrls(stepUrl)) collector.addCookieHeader(cm.getCookie(u)) }
        val keys = collector.storageKeys
        if (keys.isNotEmpty()) {
            val js = "(function(){var o={};" + JSONArray(keys) + ".forEach(function(k){try{var v=localStorage.getItem(k);if(v!==null)o[k]=v}catch(e){}});return JSON.stringify(o)})()"
            webView?.evaluateJavascript(js) { result ->
                runCatching {
                    // evaluateJavascript returns the string JSON-encoded.
                    val o = JSONObject(JSONArray("[$result]").getString(0))
                    synchronized(collector) { o.keys().forEach { k -> collector.addLocalStorage(k, o.getString(k)) } }
                }
                done()
            }
        } else {
            done()
        }
    }

    private fun done() {
        if (finishing || !synchronized(collector) { collector.complete }) return
        finishing = true
        status = "Signed in. Connecting…"
        // Let the site finish writing its session before leaving.
        handler.postDelayed({
            val values = synchronized(collector) {
                for (u in collector.cookieUrls(stepUrl)) collector.addCookieHeader(CookieManager.getInstance().getCookie(u))
                collector.values()
            }
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_RESULT, JSONObject(values as Map<*, *>).toString()))
            finish()
        }, SETTLE_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    /** Launches the sign-in for a cookie step; the result is the field values, or null when cancelled. */
    class Contract : ActivityResultContract<Contract.Input, Map<String, String>?>() {
        data class Input(val title: String, val url: String, val userAgent: String?, val fields: List<CookieField>)

        override fun createIntent(context: Context, input: Input): Intent =
            Intent(context, WebSignInActivity::class.java)
                .putExtra(EXTRA_TITLE, input.title)
                .putExtra(EXTRA_URL, input.url)
                .putExtra(EXTRA_USER_AGENT, input.userAgent)
                .putExtra(EXTRA_FIELDS, fieldsJson(input.fields))

        override fun parseResult(resultCode: Int, intent: Intent?): Map<String, String>? {
            if (resultCode != Activity.RESULT_OK) return null
            val o = JSONObject(intent?.getStringExtra(EXTRA_RESULT) ?: return null)
            return o.keys().asSequence().associateWith { o.getString(it) }
        }
    }

    companion object {
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_USER_AGENT = "userAgent"
        private const val EXTRA_FIELDS = "fields"
        private const val EXTRA_RESULT = "values"
        private const val POLL_MS = 1_000L
        private const val SETTLE_MS = 1_500L

        internal fun fieldsJson(fields: List<CookieField>): String = JSONArray(
            fields.map { f ->
                JSONObject().put("id", f.id).put("required", f.required).put(
                    "sources",
                    JSONArray(
                        f.sources.map { s ->
                            JSONObject().put("type", s.type).put("name", s.name)
                                .put("cookie_domain", s.cookieDomain ?: JSONObject.NULL)
                                .put("request_url_regex", s.requestUrlRegex ?: JSONObject.NULL)
                        },
                    ),
                )
            },
        ).toString()

        internal fun parseFields(json: String): List<CookieField> {
            val arr = JSONArray(json)
            return (0 until arr.length()).map { i ->
                val f = arr.getJSONObject(i)
                val src = f.getJSONArray("sources")
                CookieField(
                    f.getString("id"),
                    f.getBoolean("required"),
                    (0 until src.length()).map { j ->
                        val s = src.getJSONObject(j)
                        CookieSource(
                            s.getString("type"),
                            s.getString("name"),
                            s.optString("cookie_domain").takeIf { !s.isNull("cookie_domain") && it.isNotEmpty() },
                            s.optString("request_url_regex").takeIf { !s.isNull("request_url_regex") && it.isNotEmpty() },
                        )
                    },
                )
            }
        }
    }
}
