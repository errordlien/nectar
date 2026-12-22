package app.nectar.desktop.calls

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Serves the call page to a browser window on this PC and carries messages
 * between the two: server-sent events to the page, POST from it.
 *
 * One server per call. It listens on 127.0.0.1 only and everything sits under
 * a random path, so other programs' web pages can't talk to the call.
 *
 * @param rewriteIndex puts Nectar's scripts into Element Call's index.html
 * @param preferredPort the same port each time lets the browser remember that
 *   you allowed the microphone and camera; any free one is used if it's taken
 */
class CallPageServer(
    private val rewriteIndex: (String) -> String,
    preferredPort: Int = 0,
    private val goneAfterMs: Long = GONE_AFTER_MS,
    /** How long the browser gets to open the page at all. */
    openWithinMs: Long = OPEN_WITHIN_MS,
    private val onMessage: (String) -> Unit,
    /** The window was closed or crashed. Called at most once, and not after [close]. */
    private val onGone: () -> Unit,
) : AutoCloseable {

    private val secret = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val server = bind(preferredPort)
    private val threads = Executors.newCachedThreadPool { Thread(it, "nectar-call-page").apply { isDaemon = true } }
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "nectar-call-timer").apply { isDaemon = true } }

    /** Null is the end of the call. */
    private val outbox = LinkedBlockingQueue<Message>()
    private val lock = Any()
    private var connections = 0
    private var goneCheck: ScheduledFuture<*>? = timer.schedule(::gone, openWithinMs, TimeUnit.MILLISECONDS)
    private var finished = false

    private class Message(val text: String?)

    val port: Int get() = server.address.port
    val pageUrl: String get() = "http://127.0.0.1:$port/$secret/index.html"

    init {
        server.executor = threads
        server.createContext("/") { exchange ->
            try {
                handle(exchange)
            } catch (_: IOException) {
                // The browser went away mid-answer.
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    fun send(message: String) {
        outbox.add(Message(message))
    }

    /** Tells the window to close itself, once it has everything sent so far. */
    fun endCall() {
        synchronized(lock) { finished = true }
        outbox.add(Message(null))
    }

    override fun close() {
        synchronized(lock) { finished = true }
        server.stop(0)
        threads.shutdownNow()
        timer.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        // The Host check stops a website from reaching this server through DNS rebinding.
        val local = exchange.requestHeaders.getFirst("Host") == "127.0.0.1:$port"
        if (!local || !path.startsWith("/$secret/")) return exchange.sendResponseHeaders(404, -1)
        when (val name = path.removePrefix("/$secret/")) {
            "nectar/events" -> events(exchange)
            "nectar/send" -> {
                val text = exchange.requestBody.readBytes().decodeToString()
                exchange.sendResponseHeaders(204, -1)
                onMessage(text)
            }
            "nectar/closed" -> {
                exchange.sendResponseHeaders(204, -1)
                gone()
            }
            else -> asset(exchange, name)
        }
    }

    private fun asset(exchange: HttpExchange, name: String) {
        val stream = name.takeIf { ".." !in it && !it.endsWith("/") }
            ?.let { CallPageServer::class.java.getResourceAsStream("/element-call/$it") }
            ?: return exchange.sendResponseHeaders(404, -1)
        val bytes = stream.use { it.readBytes() }
            .let { if (name == "index.html") rewriteIndex(it.decodeToString()).encodeToByteArray() else it }
        exchange.responseHeaders.add("Content-Type", TYPES[name.substringAfterLast('.')] ?: "application/octet-stream")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        // The address holds the way into the call; never pass it on.
        exchange.responseHeaders.add("Referrer-Policy", "no-referrer")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private fun events(exchange: HttpExchange) {
        exchange.responseHeaders.add("Content-Type", "text/event-stream")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.sendResponseHeaders(200, 0)
        synchronized(lock) {
            connections++
            goneCheck?.cancel(false)
        }
        try {
            val out = exchange.responseBody
            while (true) {
                val message = outbox.poll(HEARTBEAT_MS, TimeUnit.MILLISECONDS)
                val text = when {
                    // Keeps the line open, and fails when nobody is there any more.
                    message == null -> ": still here\n\n"
                    message.text == null -> "event: close\ndata: \n\n"
                    // JSON has no raw line breaks, so one data line holds it.
                    else -> "data: ${message.text}\n\n"
                }
                try {
                    out.write(text.encodeToByteArray())
                    out.flush()
                } catch (e: IOException) {
                    // Not delivered; the next connection gets it (order kept, as nothing else reads).
                    if (message != null) requeue(message)
                    throw e
                }
                if (message != null && message.text == null) return
            }
        } catch (_: InterruptedException) {
            // Closing down.
        } finally {
            synchronized(lock) {
                connections--
                if (connections == 0 && !finished) {
                    // A dropped line reconnects by itself within seconds; a closed window doesn't.
                    goneCheck = runCatching { timer.schedule(::gone, goneAfterMs, TimeUnit.MILLISECONDS) }.getOrNull()
                }
            }
        }
    }

    private fun requeue(message: Message) {
        val later = ArrayList<Message>().also(outbox::drainTo)
        outbox.add(message)
        outbox.addAll(later)
    }

    private fun gone() {
        synchronized(lock) {
            if (finished) return
            finished = true
        }
        onGone()
    }

    private companion object {
        const val HEARTBEAT_MS = 5_000L
        const val GONE_AFTER_MS = 8_000L
        const val OPEN_WITHIN_MS = 60_000L

        val TYPES = mapOf(
            "html" to "text/html; charset=utf-8",
            "js" to "text/javascript; charset=utf-8",
            "css" to "text/css; charset=utf-8",
            "json" to "application/json",
            "wasm" to "application/wasm",
            "svg" to "image/svg+xml",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
        )

        fun bind(port: Int): HttpServer {
            val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            return try {
                HttpServer.create(InetSocketAddress(loopback, port), 0)
            } catch (e: BindException) {
                if (port == 0) throw e
                HttpServer.create(InetSocketAddress(loopback, 0), 0)
            }
        }
    }
}
