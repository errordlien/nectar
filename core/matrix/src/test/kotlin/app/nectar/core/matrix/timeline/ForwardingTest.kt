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

    @Test
    fun replyQuotesAreDroppedButFormattingKept() {
        val reply = MessageBody.Text(
            "> <@ana:example.org> lunch?\n\nyes **please**",
            html = "<mx-reply><blockquote>lunch?</blockquote></mx-reply>yes <strong>please</strong>",
        )
        val forwarded = Forwarding.withoutReplyFallback(reply)
        assertEquals("yes **please**", forwarded.body)
        assertEquals("yes <strong>please</strong>", forwarded.html)

        val plain = MessageBody.Text("> quoting is fine", html = "<blockquote>quoting is fine</blockquote>")
        assertEquals(plain, Forwarding.withoutReplyFallback(plain))
    }
}
