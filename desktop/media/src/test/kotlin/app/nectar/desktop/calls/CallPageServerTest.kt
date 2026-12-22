package app.nectar.desktop.calls

import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPageServerTest {

    private val received = LinkedBlockingQueue<String>()
    private val gone = CountDownLatch(1)
    private val server = CallPageServer({ "<!--nectar-->$it" }, goneAfterMs = 200, onMessage = received::add, onGone = gone::countDown)
    private val base = server.pageUrl.removeSuffix("index.html")

    @After
    fun tearDown() = server.close()

    private fun open(url: String) = URI(url).toURL().openConnection() as HttpURLConnection

    @Test
    fun `serves Element Call with the scripts added`() {
        val page = open(server.pageUrl)
        assertEquals(200, page.responseCode)
        val html = page.inputStream.readBytes().decodeToString()
        assertTrue(html.startsWith("<!--nectar-->"))
        val script = Regex("""src="\./(assets/index-[^"]+\.js)"""").find(html)!!.groupValues[1]
        val js = open(base + script)
        assertEquals(200, js.responseCode)
        assertEquals("text/javascript; charset=utf-8", js.contentType)
    }

    @Test
    fun `answers nothing without the secret path`() {
        assertEquals(404, open("http://127.0.0.1:${server.port}/index.html").responseCode)
        assertEquals(404, open("http://127.0.0.1:${server.port}/").responseCode)
        assertEquals(404, open(base + "missing.js").responseCode)
        assertEquals(404, open("http://localhost:${server.port}/" + server.pageUrl.substringAfter("${server.port}/")).responseCode)
    }

    @Test
    fun `carries messages both ways and ends the call`() {
        server.send("""{"n":1}""") // Before the page has connected.
        val events = open(base + "nectar/events").inputStream.bufferedReader()
        assertEquals("""data: {"n":1}""", events.readLine())
        events.readLine()
        server.send("""{"n":2}""")
        assertEquals("""data: {"n":2}""", events.readLine())
        events.readLine()

        val post = open(base + "nectar/send").apply { requestMethod = "POST"; doOutput = true }
        post.outputStream.use { it.write("héllo".encodeToByteArray()) }
        assertEquals(204, post.responseCode)
        assertEquals("héllo", received.poll(2, TimeUnit.SECONDS))

        server.endCall()
        assertEquals("event: close", events.readLine())
        assertFalse("ending the call isn't losing the window", gone.await(500, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `notices the window closing`() {
        val post = open(base + "nectar/closed").apply { requestMethod = "POST"; doOutput = true }
        post.outputStream.close()
        assertEquals(204, post.responseCode)
        assertTrue(gone.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun `takes another port when the usual one is busy`() {
        CallPageServer({ it }, preferredPort = server.port, onMessage = {}, onGone = {}).use {
            assertNotEquals(server.port, it.port)
        }
    }
}
