package app.nectar.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import app.nectar.core.matrix.media.MediaRef
import app.nectar.core.matrix.timeline.AttachmentKind
import app.nectar.core.matrix.timeline.EventRef
import app.nectar.core.matrix.timeline.MessageBody
import app.nectar.core.matrix.timeline.SendState
import app.nectar.core.matrix.timeline.TimelineEntry
import app.nectar.desktop.isWindows
import java.io.File
import org.jetbrains.skia.Bitmap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Plays real files with Windows' own player, drawn off screen. The clips are a second of red, then one of blue. */
@OptIn(InternalComposeUiApi::class)
class VideoPlayerTest {

    @After
    fun close() = OpenVideo.closeAll()

    @Test
    fun `a GIF sent as a video plays on a loop, and stops when told to`() {
        assumeTrue(isWindows)
        var playing by mutableStateOf(true)
        scene({ GifVideo(attachment(isGif = true), { file("silent.mp4") }, playing, Modifier.fillMaxSize()) }) {
            waitFor("red") { isRed(it) }
            waitFor("blue") { isBlue(it) }
            waitFor("red again") { isRed(it) }
            playing = false
            render()
            Thread.sleep(500)
            val paused = render()
            repeat(25) {
                Thread.sleep(60)
                assertEquals("still playing", isRed(paused), isRed(render()))
            }
        }
    }

    @Test
    fun `a video with sound plays in the viewer and pauses with Space`() {
        assumeTrue(isWindows)
        val video = message(attachment(isGif = false))
        scene({ ImageViewerContent(video, listOf(video), { file("sound.mp4") }, {}, { _, _ -> }, { null }, {}) }) {
            waitFor("red") { isRed(it) }
            sendKey(Key.Spacebar)
            render()
            Thread.sleep(300)
            repeat(25) {
                Thread.sleep(60)
                assertTrue("still playing", isRed(render()))
            }
            sendKey(Key.Spacebar)
            waitFor("blue") { isBlue(it) }
        }
    }

    @Test
    fun `leaves no copy behind`() {
        assumeTrue(isWindows)
        val video = OpenVideo.open(file("silent.mp4"), isGif = true)
        val root = File(System.getProperty("java.io.tmpdir"), "nectar-video")
        assertEquals(1, root.listFiles()?.size)
        video.close()
        OpenVideo.closeAll()
        assertEquals(0, root.listFiles()?.size)
    }

    private class Screen(val scene: ImageComposeScene) {
        private var time = 0L

        /** The colour in the middle. */
        fun render(): Int {
            time += 16_000_000
            return Bitmap.makeFromImage(scene.render(time)).use { it.getColor(200, 150) }
        }

        fun waitFor(what: String, matches: (Int) -> Boolean) {
            val end = System.nanoTime() + 20_000_000_000
            while (true) {
                val color = render()
                if (matches(color)) return
                assertTrue("never $what, but ${Integer.toHexString(color)}", System.nanoTime() < end)
                Thread.sleep(15)
            }
        }

        fun sendKey(key: Key) = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))

        // Video colours come out slightly off.
        fun isRed(color: Int) = (color shr 16 and 0xFF) > 200 && (color and 0xFF) < 60
        fun isBlue(color: Int) = (color and 0xFF) > 200 && (color shr 16 and 0xFF) < 60
    }

    private fun scene(content: @Composable () -> Unit, block: Screen.() -> Unit) {
        val scene = ImageComposeScene(400, 300) { content() }
        try {
            Screen(scene).block()
        } finally {
            scene.close()
        }
    }

    private fun file(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/video/$name")).use { it.readBytes() }

    private fun attachment(isGif: Boolean) = MessageBody.Attachment(
        AttachmentKind.Video, "clip.mp4", null, MediaRef.fromMxcUrl("mxc://a/clip"), null, "video/mp4", null, 160, 120, isGif,
    )

    private fun message(body: MessageBody) = TimelineEntry.Message(
        key = "clip",
        id = EventRef.Remote("\$clip"),
        senderId = "@a:a",
        senderName = "Alice",
        senderAvatarUrl = null,
        isOwn = false,
        timestampMillis = 0,
        body = body,
        isEdited = false,
        reactions = emptyList(),
        sendState = SendState.Sent,
    )
}
