package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import app.nectar.desktop.DesktopCall
import app.nectar.desktop.DesktopPlatform
import app.nectar.desktop.calls.CallPageServer
import app.nectar.desktop.calls.CallWebView
import java.awt.Color
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The call page inside a Compose window, on a real Windows desktop with a
 * stand-in page. CI gives the browser engine a pretend camera and picks the
 * screen to share for it.
 */
class CallStageTest {

    private val said = LinkedBlockingQueue<String>()
    private val robot by lazy { Robot() }

    private var shown by mutableStateOf(true)
    private var dialog by mutableStateOf(false)

    @Test
    fun `the page shows in the window, gets camera and screen, and survives being hidden`() {
        DesktopPlatform.locateNativeLibrary()
        assumeTrue("nectar_webview.dll isn't here", CallWebView.isAvailable)

        val events = LinkedBlockingQueue<CallWebView.Event>()
        CallPageServer({ PAGE }, onMessage = said::add, onGone = {}).use { server ->
            val view = CallWebView.open(server.pageUrl, File("build/call-view"), events::add)
            assertNotNull(view)
            view!!.use {
                assertEquals(CallWebView.Event.Ready, events.poll(60, TimeUnit.SECONDS))
                val window = onUi {
                    ComposeWindow().apply {
                        setContent {
                            Box(Modifier.fillMaxSize()) {
                                if (shown) CallStage(DesktopCall("!room", view = view), Modifier.fillMaxSize())
                                if (dialog) AlertDialog(onDismissRequest = {}, confirmButton = {})
                            }
                        }
                        setBounds(60, 60, 700, 500)
                        isAlwaysOnTop = true
                        isVisible = true
                    }
                }
                try {
                    val middle = { Point(window.locationOnScreen).apply { translate(window.width / 2, window.height / 2) } }

                    expectPage(true, middle(), "shown")
                    expectToHear("camera and microphone: 2")

                    // The page needs a click before it may ask for the screen, like the real one.
                    middle().let { robot.mouseMove(it.x, it.y) }
                    robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                    expectToHear("screen: live")

                    onUi { window.setSize(860, 620) }
                    expectToHear("size: ", since = "resize")
                    expectPage(true, middle(), "resized")

                    onUi { dialog = true }
                    expectPage(false, middle(), "under-a-dialog")
                    onUi { dialog = false }
                    expectPage(true, middle(), "after-the-dialog")

                    onUi { shown = false }
                    expectPage(false, middle(), "other-chat")
                    said.clear()
                    expectToHear("still here: live")
                    onUi { shown = true }
                    expectPage(true, middle(), "back")
                } finally {
                    capture("last")
                    onUi { window.dispose() }
                }
                // The window is gone; the call is not.
                said.clear()
                expectToHear("still here: live")
            }
        }
        assertTrue("$events", events.isEmpty())
    }

    private fun <T> onUi(block: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun expectToHear(start: String, since: String = "") {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        val heard = mutableListOf<String>()
        while (System.nanoTime() < until) {
            val next = said.poll(1, TimeUnit.SECONDS) ?: continue
            if (next.startsWith(start)) return
            heard += next
        }
        capture("silent")
        throw AssertionError("The page never said \"$start\" $since. It said: ${heard.distinct()}")
    }

    /** The page is one flat colour, which nothing else on screen has. */
    private fun expectPage(visible: Boolean, at: Point, name: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while ((robot.getPixelColor(at.x, at.y) == PAGE_COLOR) != visible) {
            if (System.nanoTime() > until) {
                capture(name)
                throw AssertionError("$name: page visible should be $visible, but ${robot.getPixelColor(at.x, at.y)} is at $at")
            }
            Thread.sleep(100)
        }
        capture(name)
    }

    private fun capture(name: String) {
        val folder = File("build/call-screens").apply { mkdirs() }
        val shot = robot.createScreenCapture(Rectangle(Toolkit.getDefaultToolkit().screenSize))
        ImageIO.write(shot, "png", File(folder, "$name.png"))
        // TEMPORARY: to look at from the log.
        val user = com.sun.jna.platform.win32.User32.INSTANCE
        java.awt.Window.getWindows().filter { it.isShowing }.forEach { w ->
            fun dump(h: com.sun.jna.platform.win32.WinDef.HWND, depth: Int) {
                val name = CharArray(128).also { user.GetClassName(h, it, 128) }.concatToString().substringBefore('\u0000')
                val r = com.sun.jna.platform.win32.WinDef.RECT().also { user.GetWindowRect(h, it) }
                println("TREE $name ${"  ".repeat(depth)} $h visible=${user.IsWindowVisible(h)} ${r.toRectangle()} style=${user.GetWindowLong(h, -16).toUInt().toString(16)} ex=${user.GetWindowLong(h, -20).toUInt().toString(16)}")
                var c = user.GetWindow(h, com.sun.jna.platform.win32.WinDef.DWORD(5))
                while (c != null) { dump(c, depth + 1); c = user.GetWindow(c, com.sun.jna.platform.win32.WinDef.DWORD(2)) }
            }
            dump(com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getComponentPointer(w)), 0)
        }
        val small = java.awt.image.BufferedImage(640, 480, java.awt.image.BufferedImage.TYPE_INT_RGB)
        small.createGraphics().drawImage(shot, 0, 0, 640, 480, null)
        val bytes = java.io.ByteArrayOutputStream().also { ImageIO.write(small, "jpg", it) }.toByteArray()
        println("SHOT $name ${java.util.Base64.getEncoder().encodeToString(bytes)}")
    }

    private companion object {
        val PAGE_COLOR = Color(0xC8, 0x32, 0x96)

        val PAGE = """
            <!doctype html><body style="background:#c83296"><script>
            const say = (text) => fetch('nectar/send', { method: 'POST', body: text });
            let screen = null;
            navigator.mediaDevices.getUserMedia({ audio: true, video: true })
              .then((s) => say('camera and microphone: ' + s.getTracks().length), (e) => say('no camera: ' + e));
            onclick = () => navigator.mediaDevices.getDisplayMedia({ video: true }).then((s) => {
              screen = s.getVideoTracks()[0];
              say('screen: ' + screen.readyState);
            }, (e) => say('no screen: ' + e));
            onresize = () => say('size: ' + innerWidth + 'x' + innerHeight);
            setInterval(() => say('still here: ' + (screen ? screen.readyState : 'not sharing')), 500);
            </script>
        """.trimIndent()
    }
}
