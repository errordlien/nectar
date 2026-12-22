package app.nectar.core.matrix.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DeferredCloseTest {

    private var closes = 0
    private val closer = DeferredClose { closes++ }

    @Test
    fun `closes at once, and only once, when nothing is held`() {
        closer.close()
        closer.close()
        assertEquals(1, closes)
    }

    @Test
    fun `waits for held work`() = runBlocking {
        closer.hold {
            closer.hold { closer.close() }
            assertEquals(0, closes)
        }
        assertEquals(1, closes)
    }

    @Test
    fun `closes after held work fails`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                closer.hold {
                    closer.close()
                    throw IllegalArgumentException()
                }
            }
        }
        assertEquals(1, closes)
    }

    @Test
    fun `refuses new work once closed`() {
        closer.close()
        assertThrows(IllegalStateException::class.java) { runBlocking { closer.hold { } } }
    }
}
