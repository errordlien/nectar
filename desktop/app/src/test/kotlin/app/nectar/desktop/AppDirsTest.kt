package app.nectar.desktop

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppDirsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val old get() = File(tmp.root, "roaming/Nectar")
    private val new get() = File(tmp.root, "local/NectarData")

    @Test
    fun `moves the data folder once`() {
        File(old, "sessions/a").mkdirs()
        File(old, "sessions/a/store").writeText("x")
        new.parentFile.mkdirs()
        assertEquals(new, AppDirs.moveData(old, new))
        assertEquals("x", File(new, "sessions/a/store").readText())
        assertFalse(old.exists())
        assertEquals(new, AppDirs.moveData(old, new))
    }

    @Test
    fun `never replaces data that is already there`() {
        old.mkdirs()
        File(old, "f").writeText("old")
        new.mkdirs()
        File(new, "f").writeText("new")
        assertEquals(new, AppDirs.moveData(old, new))
        assertEquals("new", File(new, "f").readText())
    }
}
