package app.nectar.calls.matrix

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.nectar.core.matrix.calls.CallPage
import app.nectar.core.matrix.calls.SharePage
import java.io.IOException
import org.json.JSONObject

/**
 * The bundled Element Call page. Serves its files from the app's assets under
 * an https address (the camera and microphone need one) and passes messages
 * both ways. Main thread only.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class CallWebView(context: Context, private val listener: Listener) : WebView(context) {

    interface Listener {
        /** For the call session: a Matrix widget message, or something about a shared screen. */
        fun onWidgetMessage(message: String)

        /** Something Nectar's own scripts say, such as `screen-start`. */
        fun onPageEvent(event: String, id: String?)

        /** The page wants the microphone and/or camera: [PermissionRequest] resource names. Answer with [grant]. */
        fun onMediaRequest(resources: List<String>, grant: (List<String>) -> Unit)

        /** The page died and can't come back. */
        fun onCrashed()
    }

    private var page: JavaScriptReplyProxy? = null
    private var destroyed = false

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // You tapped "call" in Nectar, not in the page; let it make sound.
        settings.mediaPlaybackRequiresUserGesture = false
        webViewClient = Client()
        webChromeClient = Chrome()
        WebViewCompat.addWebMessageListener(this, "nectarHost", setOf(ORIGIN)) { _, message, _, isMainFrame, reply ->
            if (isMainFrame) onMessage(message, reply)
        }
    }

    private fun onMessage(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        page = reply
        if (message.type != WebMessageCompat.TYPE_STRING) return
        val text = message.data ?: return
        val own = if (text.startsWith("{\"nectar\"")) runCatching { JSONObject(text) }.getOrNull() else null
        val event = own?.optString("nectar").orEmpty()
        if (own != null && !event.startsWith("share-")) {
            listener.onPageEvent(event, own.optString("id").ifEmpty { null })
        } else {
            listener.onWidgetMessage(text)
        }
    }

    /** Sends a widget message or a `{"nectar": …}` object to the page. */
    fun send(message: String) {
        if (!destroyed) page?.postMessage(message)
    }

    fun sendFrame(jpeg: ByteArray) {
        if (!destroyed && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) page?.postMessage(jpeg)
    }

    /** Runs one of Element Call's `window.controls`, if the page is far enough along to have it. */
    fun control(call: String) {
        if (!destroyed) evaluateJavascript("try { window.controls.$call } catch (e) { console.warn(e) }", null)
    }

    override fun destroy() {
        destroyed = true
        page = null
        super.destroy()
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            // Everything else (LiveKit, the sign-in service) goes to the network as usual.
            if (request.url.host == HOST) serve(request.url) else null

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.host == HOST) return false
            // Links lead out of the call, never away from it.
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // Nothing to open it with.
            }
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            destroyed = true
            listener.onCrashed()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val wanted = request.resources.filter {
                it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
            }
            if (request.origin.host != HOST || wanted.isEmpty()) return request.deny()
            listener.onMediaRequest(wanted) { granted ->
                if (granted.isEmpty()) request.deny() else request.grant(granted.toTypedArray())
            }
        }
    }

    private fun serve(url: Uri): WebResourceResponse {
        val name = url.path.orEmpty().removePrefix("/")
        val stream = try {
            if (name.startsWith("element-call/") && ".." !in name) context.assets.open(name) else null
        } catch (_: IOException) {
            null
        } ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
        val body = if (name == INDEX) {
            val html = stream.use { it.readBytes() }.decodeToString()
            CallPage.inject(html, scripts()).byteInputStream()
        } else {
            stream
        }
        val type = TYPES[name.substringAfterLast('.')] ?: "application/octet-stream"
        return WebResourceResponse(type, if (type.startsWith("text/")) "utf-8" else null, body)
    }

    private fun scripts() = buildList {
        add(CallPage.BRIDGE)
        add(CONTROLS)
        // Without it the page sees no getDisplayMedia and hides the button.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) add(CallPage.SCREEN_SHARE)
        add(SharePage.SHARER)
        add(SharePage.CHANNEL)
        add(SharePage.VIEWER)
    }

    companion object {
        /** Reserved by Google for apps' own content; it never resolves to a real server. */
        private const val HOST = "appassets.androidplatform.net"
        private const val ORIGIN = "https://$HOST"
        private const val INDEX = "element-call/index.html"
        const val PAGE_URL = "$ORIGIN/$INDEX"

        /** False on a web view too old for calls (before Chrome 83). */
        fun isSupported(): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)

        /** Element Call sets `window.controls` when it starts and expects the app to fill in the callbacks. */
        private const val CONTROLS = """
(() => {
  const tell = (what, id) => window.nectarHost.postMessage(JSON.stringify({ nectar: what, id }));
  let controls;
  Object.defineProperty(window, 'controls', {
    configurable: true,
    get: () => controls,
    set: (value) => {
      value.onAudioDeviceSelect = (id) => tell('audio-select', id);
      value.onAudioPlaybackStarted = () => tell('audio-started');
      value.onBackButtonPressed = () => tell('back');
      controls = value;
    },
  });
})();
"""

        private val TYPES = mapOf(
            "html" to "text/html",
            "js" to "text/javascript",
            "css" to "text/css",
            "json" to "application/json",
            "wasm" to "application/wasm",
            "svg" to "image/svg+xml",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
        )
    }
}
