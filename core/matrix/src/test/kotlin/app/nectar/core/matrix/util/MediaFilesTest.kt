package app.nectar.core.matrix.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaFilesTest {

    private fun bytes(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun `recognises pictures and videos`() {
        assertEquals("jpg", MediaFiles.extensionOf(bytes("\u00FF\u00D8\u00FF\u00E0")))
        assertEquals("png", MediaFiles.extensionOf(bytes("\u0089PNG\r\n")))
        assertEquals("webp", MediaFiles.extensionOf(bytes("RIFF0000WEBPVP8 ")))
        assertEquals("mp4", MediaFiles.extensionOf(bytes("0000ftypisom")))
        assertEquals("heic", MediaFiles.extensionOf(bytes("0000ftypheic")))
        assertEquals("mov", MediaFiles.extensionOf(bytes("0000ftypqt  ")))
    }

    @Test
    fun `refuses programs and anything unknown`() {
        assertNull(MediaFiles.extensionOf(bytes("MZ\u0090\u0000")))
        assertNull(MediaFiles.extensionOf(bytes("<html><script>")))
        assertNull(MediaFiles.extensionOf(ByteArray(0)))
    }
}
