package app.nectar.desktop

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs on CI's Windows machine; other systems have no such mark. */
class DownloadedFilesTest {
    @Test
    fun `Windows sees a saved file as downloaded`() {
        assumeTrue(isWindows)
        val dir = Files.createTempDirectory("nectar-mark").toFile()
        try {
            val file = dir.resolve("report.pdf")
            assertTrue(saveReceived(file, "hello".toByteArray()))
            assertEquals("hello", file.readText())
            val zone = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "Get-Content -LiteralPath '${file.path}' -Stream Zone.Identifier",
            ).redirectErrorStream(true).start().inputStream.bufferedReader().readText()
            assertTrue(zone, "ZoneId=3" in zone)
        } finally {
            dir.deleteRecursively()
        }
    }
}
