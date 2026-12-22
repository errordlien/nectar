package app.nectar.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picture viewer, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ImageViewerTest {

    @Test
    fun `shows the picture, steps to the next one, zooms, and closes beside it`() {
        val images = listOf(message("red"), message("blue"))
        val files = mapOf("mxc://a/red" to png(RED, 400, 200), "mxc://a/blue" to png(BLUE, 400, 200))
        var shown by mutableStateOf(images[0])
        var closed = false
        val scene = ImageComposeScene(800, 600) {
            ImageViewerContent(
                shown,
                images,
                load = { files.getValue(it.value) },
                onShow = { shown = it },
                onSave = { _, _ -> },
                onOpenElsewhere = { null },
                onDismiss = { closed = true },
            )
        }
        try {
            var time = 0L
            fun pixel(x: Int, y: Int): Int {
                time += 16_000_000
                return Bitmap.makeFromImage(scene.render(time)).use { it.getColor(x, y) }
            }
            fun waitFor(color: Int, x: Int, y: Int) {
                val end = System.nanoTime() + 20_000_000_000
                while (pixel(x, y) != color) {
                    assertTrue("(${x}, $y) is ${Integer.toHexString(pixel(x, y))}, not ${Integer.toHexString(color)}", System.nanoTime() < end)
                    Thread.sleep(10)
                }
            }
            fun click(x: Float, y: Float) {
                scene.sendPointerEvent(PointerEventType.Press, Offset(x, y))
                scene.sendPointerEvent(PointerEventType.Release, Offset(x, y))
            }

            waitFor(RED, 400, 330)
            // At its own size, not stretched to the window.
            assertTrue(pixel(150, 330) != RED)

            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            waitFor(BLUE, 400, 330)
            assertEquals(images[1], shown)
            // There's nothing after it.
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            assertEquals(images[1], shown)

            repeat(4) { scene.sendPointerEvent(PointerEventType.Scroll, Offset(400f, 330f), scrollDelta = Offset(0f, -1f)) }
            waitFor(BLUE, 150, 330)
            scene.sendKeyEvent(KeyEvent(Key.Zero, KeyEventType.KeyDown))
            assertTrue(pixel(150, 330) != BLUE)

            assertFalse(closed)
            // Clicks right after opening don't count.
            Thread.sleep(1100)
            click(150f, 330f)
            val end = System.nanoTime() + 20_000_000_000
            while (!closed && System.nanoTime() < end) {
                pixel(0, 0)
                Thread.sleep(10)
            }
            assertTrue("a click beside the picture didn't close it", closed)
        } finally {
            scene.close()
        }
    }

    @Test
    fun `zooming keeps the point under the mouse in place`() {
        val zoom = ZoomState().apply { view = Size(1000f, 800f); image = Size(4000f, 3200f) }
        zoom.zoomBy(2f, Offset(750f, 200f))
        // That point was 250 right of and 200 above the middle; doubled, the picture moves back by as much.
        assertEquals(Offset(-250f, 200f), zoom.offset)
        zoom.zoomBy(0.5f, Offset(750f, 200f))
        assertEquals(1f, zoom.scale)
        assertEquals(Offset.Zero, zoom.offset)
    }

    @Test
    fun `a picture can't be dragged out of view`() {
        val zoom = ZoomState().apply { view = Size(1000f, 800f); image = Size(4000f, 1600f) }
        zoom.panBy(Offset(300f, 300f))
        assertEquals(Offset.Zero, zoom.offset)
        zoom.zoomBy(2f)
        zoom.panBy(Offset(9000f, 9000f))
        // 2000 x 800 now: 500 to spare each side, none above or below.
        assertEquals(Offset(500f, 0f), zoom.offset)
        assertFalse(ZoomState().covers(Offset.Zero.copy(x = 5f)))
    }

    @Test
    fun `opens ordinary, huge and unreadable files`() {
        assertEquals(Size(40f, 20f), openImage(png(RED, 40, 20)).size)
        assertEquals(Size(8192f, 8f), openImage(png(RED, 16384, 16)).size)
        assertThrows(IllegalStateException::class.java) { openImage("<html>".toByteArray()) }
    }

    private fun message(name: String) = TimelineEntry.Message(
        key = name,
        id = EventRef.Remote("\$$name"),
        senderId = "@a:a",
        senderName = "Alice",
        senderAvatarUrl = null,
        isOwn = false,
        timestampMillis = 0,
        body = MessageBody.Attachment(AttachmentKind.Image, "$name.png", null, MediaRef.fromMxcUrl("mxc://a/$name"), null, "image/png", null, null, null),
        isEdited = false,
        reactions = emptyList(),
        sendState = SendState.Sent,
    )

    private fun png(color: Int, width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, color)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private companion object {
        const val RED = 0xFFFF0000.toInt()
        const val BLUE = 0xFF0000FF.toInt()
    }
}
