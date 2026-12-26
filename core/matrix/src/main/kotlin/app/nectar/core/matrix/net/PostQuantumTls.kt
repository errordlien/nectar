package app.nectar.core.matrix.net

import java.net.Socket
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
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
        context.init(null, trust.trustManagers.map(::understandingConscrypt).toTypedArray(), null)
        return context.socketFactory
    }

    /** Android's trust manager is made for Conscrypt already, so only Java's own is wrapped. */
    private fun understandingConscrypt(manager: TrustManager): TrustManager =
        if (manager is X509ExtendedTrustManager && manager.javaClass.name.startsWith("sun.security.ssl.")) {
            JavaTrustManager(manager)
        } else {
            manager
        }
}

/**
 * Java's trust manager, for use by Conscrypt. TLS 1.3 no longer names a key
 * exchange with the certificate: Conscrypt then says "GENERIC" and Java says
 * "UNKNOWN", and Java refuses every certificate that comes with a word it
 * doesn't know ("Unknown authType: GENERIC"). This only translates that word;
 * [java] still does every check, including the server's name.
 */
private class JavaTrustManager(private val java: X509ExtendedTrustManager) : X509ExtendedTrustManager() {
    private fun translate(authType: String) = if (authType == "GENERIC") "UNKNOWN" else authType

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        java.checkServerTrusted(chain, translate(authType))

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        java.checkServerTrusted(chain, translate(authType), socket)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        java.checkServerTrusted(chain, translate(authType), engine)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        java.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        java.checkClientTrusted(chain, authType, socket)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        java.checkClientTrusted(chain, authType, engine)

    override fun getAcceptedIssuers(): Array<X509Certificate> = java.acceptedIssuers
}
