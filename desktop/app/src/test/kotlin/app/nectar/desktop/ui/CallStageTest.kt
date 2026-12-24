package app.nectar.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.dp
import app.nectar.desktop.DesktopCall
import app.nectar.desktop.DesktopPlatform
import app.nectar.desktop.calls.CallPageServer
import app.nectar.desktop.calls.CallWebView
import java.awt.Color
import java.awt.Point
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
    private var typed by mutableStateOf("")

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
                                Column {
                                    if (shown) CallStage(DesktopCall(accountId = "@me:x", roomId = "!room", view = view), Modifier.weight(1f))
                                    TextField(typed, { typed = it }, Modifier.fillMaxWidth().height(80.dp))
                                }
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
                    click(middle())
                    expectToHear("screen: live")

                    // The keyboard goes where you click. (The "sharing your screen" bar has it first.)
                    click(middle())
                    press(KeyEvent.VK_A)
                    expectToHear("key: a")
                    click(Point(middle().x, window.locationOnScreen.y + window.height - 50))
                    press(KeyEvent.VK_B)
                    expectTyped("b")
                    click(middle())
                    press(KeyEvent.VK_C)
                    expectToHear("key: c")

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
                    onUi { window.dispose() }
                }
                // The window is gone; the call is not.
                said.clear()
                expectToHear("still here: live")
            }
        }
        assertTrue("$events", events.isEmpty())
    }

    private fun click(at: Point) {
        robot.mouseMove(at.x, at.y)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
        Thread.sleep(500)
    }

    private fun press(key: Int) {
        robot.keyPress(key)
        robot.keyRelease(key)
    }

    private fun expectTyped(text: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (onUi { typed } != text) {
            if (System.nanoTime() > until) {
                throw AssertionError("The message box should say \"$text\", but says \"${onUi { typed }}\"")
            }
            Thread.sleep(100)
        }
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
        throw AssertionError("The page never said \"$start\" $since. It said: ${heard.distinct()}")
    }

    /** The page is one flat colour, which nothing else on screen has. */
    private fun expectPage(visible: Boolean, at: Point, name: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while ((robot.getPixelColor(at.x, at.y) == PAGE_COLOR) != visible) {
            if (System.nanoTime() > until) {
                throw AssertionError("$name: page visible should be $visible, but ${robot.getPixelColor(at.x, at.y)} is at $at")
            }
            Thread.sleep(100)
        }
    }

    private companion object {
        val PAGE_COLOR = Color(0xC8, 0x32, 0x96)

        val PAGE = """
            <!doctype html><body style="background:#c83296"><script>
            const say = (text) => fetch('nectar/send', { method: 'POST', body: text });
            let screen = null;
            navigator.mediaDevices.getUserMedia({ audio: true, video: true })
              .then((s) => say('camera and microphone: ' + s.getTracks().length), (e) => say('no camera: ' + e));
            onkeydown = (e) => say('key: ' + e.key);
            onclick = () => screen || navigator.mediaDevices.getDisplayMedia({ video: true }).then((s) => {
              screen = s.getVideoTracks()[0];
              say('screen: ' + screen.readyState);
            }, (e) => say('no screen: ' + e));
            onresize = () => say('size: ' + innerWidth + 'x' + innerHeight);
            setInterval(() => say('still here: ' + (screen ? screen.readyState : 'not sharing')), 500);
            </script>
        """.trimIndent()
    }
}
