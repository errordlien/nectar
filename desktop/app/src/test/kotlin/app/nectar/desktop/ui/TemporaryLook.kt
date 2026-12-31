@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package app.nectar.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.renderComposeScene
import androidx.compose.ui.unit.Density
import app.nectar.core.matrix.calls.CallDevice
import app.nectar.core.matrix.calls.CallPage
import app.nectar.core.matrix.calls.ScreenSharing
import app.nectar.desktop.DesktopCall
import app.nectar.desktop.DesktopPlatform
import app.nectar.desktop.calls.CallPageServer
import app.nectar.desktop.calls.CallWebView
import app.nectar.desktop.calls.ScreenTools
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

class TemporaryLook {
    private fun put(name: String, bytes: ByteArray) =
        Base64.getEncoder().encodeToString(bytes).chunked(3000).forEach { println("LOOK $name $it") }

    private fun put(name: String, image: BufferedImage) =
        put(name, ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray())

    @Test
    fun picker() {
        DesktopPlatform.locateNativeLibrary()
        assumeTrue(ScreenTools.isAvailable)
        val robot = Robot()
        println("Had " + System.getenv("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS"))
        com.sun.jna.platform.win32.Kernel32.INSTANCE.SetEnvironmentVariable("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS", "--no-first-run")
        val screen = Rectangle(Toolkit.getDefaultToolkit().screenSize)
        val html = CallPage.inject(
            "<!doctype html><head></head><body style='background:#224'><script>" +
                "onclick = () => navigator.mediaDevices.getDisplayMedia({ video: true, audio: true, selfBrowserSurface: 'include', surfaceSwitching: 'include', systemAudio: 'include' })" +
                ".catch((e) => { document.title = String(e); });</script>",
            listOf(CallPage.HTTP_HOST),
        )
        CallPageServer({ html }, onMessage = {}, onGone = {}).use { server ->
            CallWebView.open(server.pageUrl, File("build/look-view")) {}!!.use { view ->
                var window: ComposeWindow? = null
                SwingUtilities.invokeAndWait {
                    window = ComposeWindow().apply {
                        setContent { CallStage(DesktopCall(accountId = "@me:x", roomId = "!room", view = view), Modifier.fillMaxSize()) }
                        setBounds(60, 20, 900, 700)
                        isVisible = true
                    }
                }
                Thread.sleep(5_000)
                robot.mouseMove(500, 660)
                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                Thread.sleep(5_000)
                put("picker1", robot.createScreenCapture(screen))
                for (n in 2..3) {
                    robot.keyPress(KeyEvent.VK_RIGHT)
                    robot.keyRelease(KeyEvent.VK_RIGHT)
                    Thread.sleep(2_500)
                    put("picker$n", robot.createScreenCapture(screen))
                }
                robot.keyPress(KeyEvent.VK_ESCAPE)
                robot.keyRelease(KeyEvent.VK_ESCAPE)
                SwingUtilities.invokeAndWait { window?.dispose() }
            }
        }
    }
}
