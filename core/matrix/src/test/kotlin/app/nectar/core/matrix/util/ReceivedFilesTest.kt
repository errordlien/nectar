package app.nectar.core.matrix.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceivedFilesTest {

    @Test
    fun `opens documents and media`() {
        for (name in listOf("report.pdf", "Budget 2026.XLSX", "song.mp3", "clip.mp4", "photos.zip")) {
            assertTrue(name, ReceivedFiles.canOpenDirectly(name))
        }
    }

    @Test
    fun `never opens programs, scripts or unknown files`() {
        val names = listOf(
            "setup.exe", "invoice.pdf.exe", "run.bat", "a.cmd", "a.ps1", "a.js", "a.vbs", "a.lnk", "a.scr", "a.msi",
            "a.hta", "a.html", "a.svg", "a.iso", "a.docm", "a.url", "a.jar", "a.reg", "noending", "", ".pdf", "a.",
            // Windows drops these endings and would run the program.
            "a.exe.", "a.exe ", "a.exe . .",
        )
        for (name in names) assertFalse(name, ReceivedFiles.canOpenDirectly(name))
    }

    @Test
    fun `shows and uses the real ending`() {
        val disguised = "photo\u202Egpj.exe"
        assertEquals("photogpj.exe", ReceivedFiles.displayName(disguised))
        assertFalse(ReceivedFiles.canOpenDirectly(disguised))
        assertFalse(ReceivedFiles.canOpenDirectly("a.exe\u200B"))
    }

    @Test
    fun `safe names stay inside their folder and keep their ending`() {
        assertEquals("_.._etc_passwd", ReceivedFiles.safeName("/../etc/passwd"))
        assertEquals("a.txt_evil", ReceivedFiles.safeName("a.txt:evil"))
        assertEquals("file", ReceivedFiles.safeName(".."))
        assertEquals("file", ReceivedFiles.safeName(" \u200B "))
        val long = ReceivedFiles.safeName("x".repeat(300) + ".pdf")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".pdf"))
    }
}
