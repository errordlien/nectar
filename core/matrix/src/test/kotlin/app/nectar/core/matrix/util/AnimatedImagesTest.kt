package app.nectar.core.matrix.util

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedImagesTest {

    private fun webp(chunk: String, flags: Int): ByteArray =
        "RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray() + chunk.toByteArray() + ByteArray(4) + flags.toByte()

    @Test
    fun `animated webp is recognised by its flag`() {
        assertTrue(AnimatedImages.isAnimatedWebp(webp("VP8X", 0x02)))
        assertTrue(AnimatedImages.isAnimatedWebp(webp("VP8X", 0x12)))
    }

    @Test
    fun `still or broken webp is not animated`() {
        assertFalse(AnimatedImages.isAnimatedWebp(webp("VP8X", 0x10)))
        assertFalse(AnimatedImages.isAnimatedWebp(webp("VP8 ", 0x02)))
        assertFalse(AnimatedImages.isAnimatedWebp(ByteArray(0)))
        assertFalse(AnimatedImages.isAnimatedWebp("RIFF".toByteArray()))
    }

    @Test
    fun `type decides for files`() {
        val file = File.createTempFile("sticker", ".webp").apply { deleteOnExit() }
        file.writeBytes(webp("VP8X", 0x02))
        assertTrue(AnimatedImages.isAnimated(file, "image/webp"))
        assertFalse(AnimatedImages.isAnimated(file, "image/png"))
        assertFalse(AnimatedImages.isAnimated(file, null))
        file.writeBytes(ByteArray(3))
        assertFalse(AnimatedImages.isAnimated(file, "image/webp"))
        assertTrue(AnimatedImages.isAnimated(file, "image/gif"))
    }
}
