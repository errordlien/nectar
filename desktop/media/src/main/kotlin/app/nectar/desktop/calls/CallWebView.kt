package app.nectar.desktop.calls

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.awt.Canvas
import java.awt.Color
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyBoundsAdapter
import java.awt.event.HierarchyEvent
import java.io.File

/**
 * The call page inside one of Nectar's own windows, on Windows: Microsoft
 * Edge's engine (WebView2), through the small library in desktop/webview.
 *
 * It lives apart from any window. [newCanvas] gives something to show it in;
 * the page moves there while that is on screen and carries on, out of sight,
 * while it isn't.
 */
class CallWebView private constructor(private val library: WebViewLibrary) : AutoCloseable {

    sealed interface Event {
        /** The page is loading. */
        data object Ready : Event

        /** No page: WebView2 is missing or wouldn't start. */
        data class Failed(val reason: String) : Event

        /** The page crashed. */
        data class Gone(val reason: String) : Event

        /** A link that belongs in the web browser. */
        data class Link(val url: String) : Event
    }

    private val lock = Any()
    private var view: Pointer? = null

    /** Held here for as long as the library may call it; JNA doesn't keep it. */
    private var callback: WebViewLibrary.EventCallback? = null

    /** A place to show the page. The last one put on screen gets it. */
    fun newCanvas(): Canvas = object : Canvas() {
        init {
            background = Color.BLACK
            addComponentListener(object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) = fitPage()
            })
            addHierarchyBoundsListener(object : HierarchyBoundsAdapter() {
                override fun ancestorMoved(e: HierarchyEvent) = fitPage()
            })
        }

        override fun addNotify() {
            super.addNotify()
            val window = Native.getComponentPointer(this)
            synchronized(lock) { view?.let { library.nectar_webview_attach(it, window) } }
        }

        override fun removeNotify() {
            // Before the native window goes, or the page would go with it.
            if (isDisplayable) {
                val window = Native.getComponentPointer(this)
                synchronized(lock) { view?.let { library.nectar_webview_detach(it, window) } }
            }
            super.removeNotify()
        }
    }

    /** Not called "layout": a canvas has one of those already, and its listeners would call that. */
    private fun fitPage() {
        synchronized(lock) { view?.let(library::nectar_webview_layout) }
    }

    /** Not from inside an event: it waits for the page's thread. */
    override fun close() {
        val closing = synchronized(lock) { view.also { view = null } } ?: return
        library.nectar_webview_close(closing)
        callback = null
    }

    companion object {
        /** False where there's no such library: not on Windows, or run from source without it. */
        val isAvailable: Boolean get() = library != null

        private val library: WebViewLibrary? by lazy {
            if (!System.getProperty("os.name").startsWith("Windows")) return@lazy null
            try {
                Native.load("nectar_webview", WebViewLibrary::class.java)
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }

        /**
         * Opens [url]. Only pages from the same address may load in it, and
         * they get the microphone and camera without asking.
         *
         * @param dataDir where the page's settings are kept, just for calls
         * @param onEvent called on the page's own thread, so it must be quick
         */
        fun open(url: String, dataDir: File, onEvent: (Event) -> Unit): CallWebView? {
            val library = library ?: return null
            dataDir.mkdirs()
            val opened = CallWebView(library)
            val callback = WebViewLibrary.EventCallback { event, text ->
                val detail = text.getWideString(0)
                when (event) {
                    1 -> onEvent(Event.Ready)
                    2 -> onEvent(Event.Failed(detail))
                    3 -> onEvent(Event.Gone(detail))
                    4 -> onEvent(Event.Link(detail))
                }
            }
            opened.callback = callback
            val address = java.net.URI(url)
            val origin = "${address.scheme}://${address.rawAuthority}"
            opened.view = library.nectar_webview_open(WString(dataDir.path), WString(url), WString(origin), callback)
                ?: return null
            return opened
        }
    }
}

/** desktop/webview/src/lib.rs. Public because JNA needs to see it. */
@Suppress("FunctionName")
interface WebViewLibrary : Library {
    fun interface EventCallback : Callback {
        fun invoke(event: Int, text: Pointer)
    }

    fun nectar_webview_open(dataDir: WString, url: WString, origin: WString, callback: EventCallback): Pointer?
    fun nectar_webview_attach(view: Pointer, parent: Pointer)
    fun nectar_webview_detach(view: Pointer, parent: Pointer)
    fun nectar_webview_layout(view: Pointer)
    fun nectar_webview_close(view: Pointer)
}
