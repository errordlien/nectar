package app.nectar.core.matrix.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardingTest {

    @Test
    fun forwardsMessagesButNotDeletedOrBlank() {
        assertTrue(Forwarding.canForward(MessageBody.Text("hi https://example.com")))
        assertFalse(Forwarding.canForward(MessageBody.Text("  ")))
        assertFalse(Forwarding.canForward(MessageBody.Redacted))
        assertTrue(Forwarding.canForward(MessageBody.Location("geo:1,2", "geo:1,2", GeoPoint(1.0, 2.0), null, false)))
    }

    @Test
    fun filenamesAreSafeOnWindowsAndKeepTheirExtension() {
        assertEquals("a_b_c.jpg", Forwarding.safeFilename("a/b:c.jpg"))
        assertEquals("file", Forwarding.safeFilename("  "))
        assertEquals("hidden", Forwarding.safeFilename(".hidden"))
        val long = Forwarding.safeFilename("x".repeat(300) + ".pdf")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".pdf"))
    }
}
