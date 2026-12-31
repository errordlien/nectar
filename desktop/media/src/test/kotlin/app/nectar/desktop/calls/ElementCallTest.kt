package app.nectar.desktop.calls

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drawing on shared screens and controlling them leans on a few details of the
 * bundled Element Call (see SharePage). This fails when an update of it drops one.
 */
class ElementCallTest {
    @Test
    fun `the bundled page still has what Nectar's screen tools look for`() {
        val index = resource("index.html")
        val script = Regex("""assets/index-[\w-]+\.js""").find(index)?.value ?: error("no main script in: $index")
        val code = resource(script)
        for (detail in listOf("data-source", "screenShare", "screen-share", "data-id", "_reliable", "createDataChannel", "getDisplayMedia")) {
            assertTrue("Element Call no longer has \"$detail\"", detail in code)
        }
    }

    private fun resource(name: String): String =
        javaClass.getResourceAsStream("/element-call/$name")!!.use { it.readBytes().decodeToString() }
}
