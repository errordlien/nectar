package app.nectar.desktop.calls

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.awt.Window

/** What's shared, by the number the browser engine gives it: a window's handle or a screen's index. */
data class SharedThing(val isWindow: Boolean, val id: Long)

/**
 * What sharing this PC's screen needs from Windows, beyond the picture the
 * browser engine takes: desktop/webview/src/control.rs.
 */
object ScreenTools {
    internal val library: ScreenLibrary? by lazy {
        if (!System.getProperty("os.name").startsWith("Windows")) return@lazy null
        try {
            Native.load("nectar_webview", ScreenLibrary::class.java)
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    /** False when not on Windows, or run from source without the library. */
    val isAvailable: Boolean get() = library != null

    /** Keeps one of Nectar's windows, already on screen, out of what others see. */
    fun leaveOutOfCapture(window: Window): Boolean = library?.nectar_leave_out_of_capture(window.handle ?: return false) == YES

    /** Lets clicks through to what's under [window], or not any more. */
    fun clickThrough(window: Window, on: Boolean) {
        library?.nectar_overlay_click_through(window.handle ?: return, if (on) YES else NO)
    }

    /** Puts [window] exactly over [thing]. False while there's nothing to cover, such as a minimised window. */
    fun cover(window: Window, thing: SharedThing): Boolean =
        library?.nectar_overlay_cover(window.handle ?: return false, if (thing.isWindow) YES else NO, thing.id) == YES

    fun titleOf(thing: SharedThing): String? {
        if (!thing.isWindow) return null
        val library = library ?: return null
        return Memory(TITLE_LENGTH * 2L).use {
            library.nectar_window_title(thing.id, it, TITLE_LENGTH)
            it.getWideString(0).ifBlank { null }
        }
    }

    private val Window.handle: Pointer? get() = if (isDisplayable) Native.getWindowPointer(this) else null

    internal const val YES = 1
    internal const val NO = 0
    private const val TITLE_LENGTH = 200
}

/**
 * Someone else's hands on this PC's mouse and keyboard, for as long as it's
 * open. What they can't touch is decided on the other side; see control.rs.
 */
class ScreenControl private constructor(private val library: ScreenLibrary, private val callback: ScreenLibrary.StopCallback) : AutoCloseable {
    private var control: Pointer? = null

    @Synchronized
    fun move(x: Double, y: Double) = mouse(0, 0, 0, x, y)

    /** @param button 0 left, 1 middle, 2 right */
    @Synchronized
    fun press(button: Int, down: Boolean, x: Double, y: Double) = mouse(if (down) 1 else 2, button, 0, x, y)

    @Synchronized
    fun wheel(across: Int, up: Int, x: Double, y: Double) = mouse(3, across, up, x, y)

    private fun mouse(action: Int, a: Int, b: Int, x: Double, y: Double) {
        control?.let { library.nectar_control_mouse(it, action, a, b, x, y) }
    }

    /** @param key a virtual key code */
    @Synchronized
    fun key(key: Int, extended: Boolean, down: Boolean) {
        control?.let { library.nectar_control_key(it, key, if (extended) 1 else 0, if (down) 1 else 0) }
    }

    @Synchronized
    fun type(text: String) {
        control?.let { library.nectar_control_text(it, WString(text)) }
    }

    @Synchronized
    fun letGo() = key(0, extended = false, down = false)

    /** Not from inside `onStopped`: it waits for that to return. */
    @Synchronized
    override fun close() {
        control?.let(library::nectar_control_close)
        control = null
    }

    companion object {
        /** @param onStopped the person at this PC pressed Ctrl+Shift+F12. From then on input does nothing. */
        fun open(thing: SharedThing, onStopped: () -> Unit): ScreenControl? {
            val library = ScreenTools.library ?: return null
            val opened = ScreenControl(library) { onStopped() }
            opened.control = library.nectar_control_open(if (thing.isWindow) 1 else 0, thing.id, opened.callback) ?: return null
            return opened
        }
    }
}

/** desktop/webview/src/lib.rs. Public because JNA needs to see it. */
@Suppress("FunctionName")
interface ScreenLibrary : Library {
    fun interface StopCallback : Callback {
        fun invoke(event: Int)
    }

    fun nectar_control_open(window: Int, id: Long, callback: StopCallback): Pointer?
    fun nectar_control_mouse(control: Pointer, action: Int, a: Int, b: Int, x: Double, y: Double)
    fun nectar_control_key(control: Pointer, key: Int, extended: Int, down: Int)
    fun nectar_control_text(control: Pointer, text: WString)
    fun nectar_control_close(control: Pointer)
    fun nectar_overlay_cover(overlay: Pointer, window: Int, id: Long): Int
    fun nectar_overlay_click_through(overlay: Pointer, on: Int)
    fun nectar_leave_out_of_capture(window: Pointer): Int
    fun nectar_window_title(window: Long, into: Pointer, size: Int)
}
