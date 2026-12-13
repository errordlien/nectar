package app.nectar.core.matrix

/**
 * Why the last TLS certificate check failed. The Rust SDK only reports
 * "error sending request for url (...)", so the verifier
 * (org.rustls.platformverifier.CertificateVerifier) records the reason here
 * and the UI can add it to the error.
 */
object TlsDiagnostics {
    data class Failure(val host: String, val reason: String, val detail: String?, val atMillis: Long)

    @Volatile var last: Failure? = null
        private set

    fun record(host: String, reason: String, detail: String?) {
        last = Failure(host, reason, detail, System.currentTimeMillis())
    }

    /** A failure for a host in [message] seen in the last [withinMillis], if any. */
    fun explain(message: String, withinMillis: Long = 60_000): Failure? {
        val failure = last ?: return null
        if (System.currentTimeMillis() - failure.atMillis > withinMillis) return null
        return failure.takeIf { message.contains(it.host, ignoreCase = true) }
    }
}
