package app.nectar.core.matrix.util

/**
 * Runs [onClose] once, but not while work started with [hold] is still going:
 * closing then waits for the last of it to finish.
 */
class DeferredClose(private val onClose: () -> Unit) : AutoCloseable {
    private var holds = 0
    private var closing = false

    /** Runs [block], keeping things open until it's done. Throws if already closed. */
    suspend fun <T> hold(block: suspend () -> T): T {
        synchronized(this) {
            check(!closing) { "This chat is closed" }
            holds++
        }
        try {
            return block()
        } finally {
            val last = synchronized(this) { --holds == 0 && closing }
            if (last) onClose()
        }
    }

    override fun close() {
        val now = synchronized(this) {
            if (closing) return
            closing = true
            holds == 0
        }
        if (now) onClose()
    }
}
