package app.nectar.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import app.nectar.core.matrix.calls.CallPage
import app.nectar.core.matrix.calls.SharePage
import app.nectar.core.matrix.calls.ShareSource
import app.nectar.core.matrix.calls.ShareStroke
import app.nectar.desktop.DesktopCall
import app.nectar.desktop.DesktopPlatform
import app.nectar.desktop.calls.CallPageServer
import app.nectar.desktop.calls.CallWebView
import app.nectar.desktop.calls.ScreenControl
import app.nectar.desktop.calls.ScreenTools
import app.nectar.desktop.calls.SharedThing
import app.nectar.desktop.thing
import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Controlling and drawing on a shared screen, on a real Windows desktop. The
 * program being shared is another process, as it always is: Nectar's own
 * windows are off limits to whoever has control.
 */
class ScreenControlTest {

    private val robot by lazy { Robot() }
    private val target by lazy(::Target)

    @Before
    fun onWindows() {
        DesktopPlatform.locateNativeLibrary()
        assumeTrue("nectar_webview.dll isn't here", ScreenTools.isAvailable)
    }

    @After
    fun close() {
        if (ScreenTools.isAvailable) target.close()
    }

    /** The other program, in its own process. What it says comes in through [heard]. */
    private class Target : AutoCloseable {
        private val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"), TargetWindow::class.java.name,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val heard = LinkedBlockingQueue<String>()

        init {
            Thread { process.inputStream.bufferedReader().forEachLine(heard::add) }.apply { isDaemon = true }.start()
        }

        val window = SharedThing(isWindow = true, id = expect("window ").toLong())

        fun expect(start: String): String {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            val others = mutableListOf<String>()
            while (System.nanoTime() < until) {
                val next = heard.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (next.startsWith(start)) return next.removePrefix(start)
                others += next
            }
            throw AssertionError("The program never said \"$start\". It said: $others")
        }

        fun expectNothing(unlike: String) {
            Thread.sleep(700)
            val said = generateSequence { heard.poll() }.toList()
            assertTrue("The program said $said", said.none { it.startsWith(unlike) })
        }

        override fun close() {
            process.destroyForcibly()
        }
    }

    @Test
    fun `a guest clicks, scrolls and types in the shared window, until you stop them`() {
        val stopped = LinkedBlockingQueue<Unit>()
        assertEquals(TargetWindow.TITLE, ScreenTools.titleOf(target.window))
        ScreenControl.open(target.window) { stopped.add(Unit) }!!.use { guest ->
            val (x, y) = 0.5 to 0.6
            guest.move(x, y)
            guest.press(0, true, x, y)
            guest.press(0, false, x, y)
            assertEquals("1", target.expect("click ").substringBefore(' '))
            guest.press(2, true, x, y)
            guest.press(2, false, x, y)
            assertEquals("3", target.expect("click ").substringBefore(' '))
            guest.wheel(0, -240, x, y)
            target.expect("wheel ")

            guest.type("Laksa für 2 🍜")
            target.expect("text Laksa für 2 🍜")
            guest.key(0xA2, false, true) // Ctrl+A, then Delete
            guest.key('A'.code, false, true)
            guest.key('A'.code, false, false)
            guest.key(0xA2, false, false)
            guest.key(0x2E, true, true)
            guest.key(0x2E, true, false)
            assertEquals("", target.expect("text "))

            val stop = listOf(KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_F12)
            stop.forEach(robot::keyPress)
            stop.reversed().forEach(robot::keyRelease)
            assertNotNull("Ctrl+Shift+F12 should stop it", stopped.poll(5, TimeUnit.SECONDS))
            guest.type("still here")
            target.expectNothing(unlike = "text")
        }
    }

    @Test
    fun `a guest can't touch Nectar, even when your whole screen is shared`() {
        var clicked = 0
        var typed = ""
        val nectar = onUi {
            JFrame("Nectar").apply {
                val field = JTextField()
                field.addMouseListener(object : MouseAdapter() {
                    override fun mousePressed(e: MouseEvent) { clicked++ }
                })
                contentPane.add(field)
                bounds = Rectangle(600, 100, 300, 200)
                isAlwaysOnTop = true
                isVisible = true
                field.document.addDocumentListener(listener { typed = field.text })
            }
        }
        try {
            val middle = Point(750, 220)
            val screen = java.awt.Toolkit.getDefaultToolkit().screenSize
            val at = { p: Point -> p.x.toDouble() / screen.width to p.y.toDouble() / screen.height }
            target.window
            ScreenControl.open(SharedThing(isWindow = false, id = 0)) {}!!.use { guest ->
                val (x, y) = at(middle)
                guest.press(0, true, x, y)
                guest.press(0, false, x, y)
                Thread.sleep(500)
                assertEquals("clicks in Nectar", 0, onUi { clicked })

                // You click in it yourself; then their typing goes nowhere.
                robot.mouseMove(middle.x, middle.y)
                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                Thread.sleep(500)
                assertEquals("your own click", 1, onUi { clicked })
                guest.type("yes")
                Thread.sleep(500)
                assertEquals("", onUi { typed })

                // The other program is fair game.
                val (tx, ty) = at(Point(200, 250))
                guest.press(0, true, tx, ty)
                guest.press(0, false, tx, ty)
                target.expect("click ")
            }
        } finally {
            onUi { nectar.dispose() }
        }
    }

    @Test
    fun `drawings lie over the window, out of the picture, and let clicks through`() {
        val drawn = LinkedBlockingQueue<Pair<Int, List<Float>>>()
        val overlay = onUi { DrawingOverlay(target.window, { id, points -> drawn.add(id to points) }, {}) }
        try {
            fun window() = java.awt.Window.getWindows().single { it.name == DrawingOverlay.NAME && it.isDisplayable }
            val now = System.nanoTime() / 1_000_000
            onUi { overlay.show(listOf(ShareStroke(1, 1, "Dana", 0xFF3B30, listOf(0f, 0.6f, 1f, 0.6f), now))) }
            Thread.sleep(1_000)
            assertTrue(onUi { window().isVisible })
            ScreenControl.open(target.window) {}!!.use { guest ->
                guest.press(0, true, 0.5, 0.6)
                guest.press(0, false, 0.5, 0.6)
                target.expect("click ")
            }
            val place = onUi { window().bounds }
            val line = Point(place.x + place.width / 4, place.y + place.height * 6 / 10)
            assertTrue("Windows should keep it out of the picture", onUi { ScreenTools.leaveOutOfCapture(window()) })
            assertEquals("what others see where the line is", TargetWindow.BACKGROUND, robot.getPixelColor(line.x, line.y))

            onUi { overlay.setPen(true) }
            Thread.sleep(300)
            generateSequence { target.heard.poll() }.toList()
            robot.mouseMove(line.x, line.y)
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
            robot.mouseMove(line.x + 40, line.y)
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
            val first = drawn.poll(5, TimeUnit.SECONDS)
            assertNotNull("your own drawing", first)
            assertEquals(0.25f, first!!.second[0], 0.02f)
            assertEquals(0.6f, first.second[1], 0.02f)
            target.expectNothing(unlike = "click")

            onUi {
                overlay.setPen(false)
                overlay.show(emptyList())
            }
            assertTrue(onUi { !window().isVisible })
        } finally {
            onUi { overlay.close() }
        }
    }

    /**
     * The whole way: Edge's engine shares something and says what, a viewer
     * points at a spot in the picture, and that's where the click lands.
     */
    @Test
    fun `a spot in the picture is the same spot on the window`() = pointAt("Nectar control target", ShareSource.Kind.Window)

    @Test
    fun `a spot in the picture is the same spot on the screen`() = pointAt("Entire", ShareSource.Kind.Screen)

    private fun pointAt(choice: String, kind: ShareSource.Kind) {
        target.window
        // Picks the thing to share, as you would in Edge's own window for it.
        val arguments = "WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS"
        val before = System.getenv(arguments)
        Kernel32.INSTANCE.SetEnvironmentVariable(arguments, "--use-fake-device-for-media-stream \"--auto-select-desktop-capture-source=$choice\"")
        val said = LinkedBlockingQueue<JSONObject>()
        val page = CallPage.inject(PAGE, listOf(CallPage.HTTP_HOST, CallPage.BRIDGE, SharePage.SHARER))
        try {
            CallPageServer({ page }, onMessage = { said.add(JSONObject(it)) }, onGone = {}).use { server ->
                CallWebView.open(server.pageUrl, File("build/share-view-$kind")) {}!!.use { view ->
                    val window = onUi {
                        ComposeWindow().apply {
                            setContent { CallStage(DesktopCall(accountId = "@me:x", roomId = "!room", view = view), Modifier.fillMaxSize()) }
                            setBounds(640, 380, 340, 260)
                            isAlwaysOnTop = true
                            isVisible = true
                        }
                    }
                    try {
                        expect(said, "ready")
                        Thread.sleep(500)
                        robot.mouseMove(810, 520)
                        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                        val started = expect(said, "share-started")
                        println("Sharing $choice: $started")
                        val source = ShareSource.of(started.getString("label"), started.getString("surface"))
                        assertEquals(kind, source.kind)
                        val thing = source.thing()!!
                        if (kind == ShareSource.Kind.Window) assertEquals(target.window, thing)
                        val spot = expect(said, "spot")
                        println("The green spot is at $spot")
                        ScreenControl.open(thing) {}!!.use { guest ->
                            val (x, y) = spot.getDouble("x") to spot.getDouble("y")
                            guest.press(0, true, x, y)
                            guest.press(0, false, x, y)
                            assertEquals("1 on the spot", target.expect("click "))
                        }
                        server.send("""{"nectar":"share-stop"}""")
                        expect(said, "share-ended")
                    } finally {
                        onUi { window.dispose() }
                    }
                }
            }
        } finally {
            Kernel32.INSTANCE.SetEnvironmentVariable(arguments, before)
        }
        assertNull(said.poll())
    }

    private fun expect(said: LinkedBlockingQueue<JSONObject>, what: String): JSONObject {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(40)
        val others = mutableListOf<JSONObject>()
        while (System.nanoTime() < until) {
            val next = said.poll(1, TimeUnit.SECONDS) ?: continue
            if (next.optString("nectar") == what) return next
            others += next
        }
        throw AssertionError("The page never said $what. It said: $others")
    }

    private fun <T> onUi(block: () -> T): T {
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        val PAGE = """
            <!doctype html><head></head><body style="background:#224"><script>
            const say = (nectar, more) => window.nectarHost.postMessage(JSON.stringify({ nectar, ...more }));
            let asked = false;
            onclick = async () => {
              if (asked) return;
              asked = true;
              try {
                const video = document.createElement('video');
                video.srcObject = await navigator.mediaDevices.getDisplayMedia({ video: true });
                await video.play();
                const canvas = document.createElement('canvas');
                const look = () => {
                  const width = canvas.width = video.videoWidth, height = canvas.height = video.videoHeight;
                  const pen = canvas.getContext('2d', { willReadFrequently: true });
                  pen.drawImage(video, 0, 0);
                  const pixels = pen.getImageData(0, 0, width, height).data;
                  let x = 0, y = 0, count = 0;
                  for (let i = 0; i < pixels.length; i += 4) {
                    if (pixels[i] > 60 || pixels[i + 1] < 200 || pixels[i + 2] > 60) continue;
                    x += (i / 4) % width; y += Math.floor(i / 4 / width); count++;
                  }
                  if (count < 100) { setTimeout(look, 300); return; }
                  say('spot', { x: (x / count + .5) / width, y: (y / count + .5) / height, width, height });
                };
                look();
              } catch (e) { say('failed', { why: String(e) }); }
            };
            say('ready');
            </script>
        """.trimIndent()
    }
}

private fun listener(changed: () -> Unit) = object : DocumentListener {
    override fun insertUpdate(e: DocumentEvent) = changed()
    override fun removeUpdate(e: DocumentEvent) = changed()
    override fun changedUpdate(e: DocumentEvent) = Unit
}

/** A program with a text box and a green spot, that says what happens to it. */
object TargetWindow {
    const val TITLE = "Nectar control target"
    val BACKGROUND = Color(0xC8, 0x32, 0x96)
    private val SPOT = Rectangle(330, 180, 24, 24)

    @JvmStatic
    fun main(args: Array<String>) {
        val out = java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8)
        SwingUtilities.invokeAndWait {
            val field = JTextField()
            val panel = object : JPanel() {
                override fun paintComponent(g: Graphics) {
                    g.color = BACKGROUND
                    g.fillRect(0, 0, width, height)
                    g.color = Color.GREEN
                    g.fillRect(SPOT.x, SPOT.y, SPOT.width, SPOT.height)
                }
            }
            panel.preferredSize = Dimension(500, 300)
            val mouse = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent) {
                    out.println("click ${e.button} ${if (SPOT.contains(e.point)) "on the spot" else "at ${e.x},${e.y}"}")
                    field.requestFocusInWindow()
                }

                override fun mouseWheelMoved(e: java.awt.event.MouseWheelEvent) = out.println("wheel ${e.wheelRotation}")
            }
            panel.addMouseListener(mouse)
            panel.addMouseWheelListener(mouse)
            field.document.addDocumentListener(listener { out.println("text ${field.text}") })
            JFrame(TITLE).apply {
                contentPane.add(field, BorderLayout.NORTH)
                contentPane.add(panel, BorderLayout.CENTER)
                setLocation(40, 40)
                pack()
                isVisible = true
                toFront()
                Thread {
                    Thread.sleep(1_000)
                    out.println("window ${com.sun.jna.Pointer.nativeValue(Native.getWindowPointer(this))}")
                }.start()
            }
        }
    }
}
