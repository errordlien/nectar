package app.nectar.core.matrix.net

import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import org.conscrypt.Conscrypt

/**
 * Makes HttpsURLConnection offer post-quantum key exchange (X25519MLKEM768),
 * so traffic recorded today can't be decrypted by a later quantum computer.
 *
 * The Rust SDK does this by itself, but the requests made from Kotlin use the
 * platform's TLS, and neither Android 17 nor Java 21 has it. Conscrypt
 * (BoringSSL) does. Servers without it get the same X25519 as before.
 *
 * Only the connection's encryption changes: certificates are still checked by
 * the platform's own trust manager, and Conscrypt isn't registered as a
 * security provider, so nothing else in the process starts using it.
 */
object PostQuantumTls {
    /**
     * Call once at startup, before the first request. Returns why it couldn't
     * be turned on, or null; without it, requests use the platform's TLS.
     */
    fun install(): Throwable? = try {
        HttpsURLConnection.setDefaultSSLSocketFactory(socketFactory())
        null
    } catch (e: Exception) {
        e
    } catch (e: LinkageError) {
        // No native library for this device.
        e
    }

    /** [trusted] is for tests; null means the platform's certificate authorities. */
    internal fun socketFactory(trusted: KeyStore? = null): SSLSocketFactory {
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(trusted)
        val context = SSLContext.getInstance("TLS", Conscrypt.newProvider())
        context.init(null, trust.trustManagers, null)
        return context.socketFactory
    }
}
