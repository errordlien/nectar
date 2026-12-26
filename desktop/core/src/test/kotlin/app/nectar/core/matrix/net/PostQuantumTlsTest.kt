package app.nectar.core.matrix.net

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder

/**
 * What Nectar really offers when it connects, read from the first message of
 * the TLS handshake. Catches an SDK or Conscrypt update that drops
 * post-quantum key exchange, which nobody would notice otherwise.
 */
class PostQuantumTlsTest {
    @Test
    fun kotlinRequestsOfferPostQuantum() {
        val groups = groupsOf { url ->
            connect(url, PostQuantumTls.socketFactory()).responseCode
        }
        assertTrue("offered $groups", X25519_MLKEM768 in groups)
        // For servers that don't have it.
        assertTrue("offered $groups", X25519 in groups)
    }

    /** Needs the native library, so it runs in the Windows build. */
    @Test
    fun matrixSdkOffersPostQuantum() {
        val dir = System.getenv("NECTAR_SDK_LIB_DIR")
        assumeTrue("NECTAR_SDK_LIB_DIR not set", !dir.isNullOrBlank())
        System.setProperty("jna.library.path", dir)
        val groups = groupsOf { url ->
            runBlocking {
                ClientBuilder()
                    .homeserverUrl(url)
                    .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.NONE)
                    .build()
                    .use { it.homeserverLoginDetails() }
            }
        }
        assertTrue("offered $groups", X25519_MLKEM768 in groups)
        assertTrue("offered $groups", X25519 in groups)
    }

    /**
     * Swapping the TLS library must not weaken certificate checks, nor refuse
     * good ones. The certificate is signed by an authority, like a real one:
     * Java skips checks on a certificate that is trusted by itself.
     */
    @Test
    fun certificatesAreStillChecked() {
        val dir = Files.createTempDirectory("nectar-tls").toFile()
        val (keys, authority) = signedCertificate(dir, "san=ip:127.0.0.1")
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keyManagers.init(keys, PASSWORD)
        val context = SSLContext.getInstance("TLS")
        context.init(keyManagers.keyManagers, null, null)
        try {
            // TLS 1.2 and 1.3 describe the certificate to the trust manager differently.
            for (version in listOf("TLSv1.3", "TLSv1.2")) {
                val server = HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
                server.httpsConfigurator = object : HttpsConfigurator(context) {
                    override fun configure(params: HttpsParameters) {
                        params.setSSLParameters(context.defaultSSLParameters.apply { protocols = arrayOf(version) })
                    }
                }
                server.createContext("/") { it.sendResponseHeaders(204, -1); it.close() }
                server.start()
                try {
                    val port = server.address.port
                    val trusting = PostQuantumTls.socketFactory(trusted = authority)
                    assertEquals(version, 204, connect("https://127.0.0.1:$port/", trusting).responseCode)
                    // Trusted certificate, wrong name.
                    assertThrows(version, SSLException::class.java) { connect("https://localhost:$port/", trusting).responseCode }
                    // Right name, but no authority we know signed it.
                    assertThrows(version, SSLException::class.java) {
                        connect("https://127.0.0.1:$port/", PostQuantumTls.socketFactory()).responseCode
                    }
                } finally {
                    server.stop(0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun connect(url: String, factory: SSLSocketFactory) =
        (URI(url).toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpsURLConnection).apply {
            sslSocketFactory = factory
            connectTimeout = 10_000
            readTimeout = 10_000
        }

    /** A server's key and certificate, and a trust store with the authority that signed it. */
    private fun signedCertificate(dir: File, san: String): Pair<KeyStore, KeyStore> {
        val file = dir.resolve("keys.p12")
        fun generate(alias: String, vararg options: String) {
            val process = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", alias,
                "-keyalg", "EC", "-dname", "CN=$alias", "-storetype", "PKCS12",
                "-keystore", file.path, "-storepass", String(PASSWORD), *options,
            ).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().decodeToString()
            assertEquals(output, 0, process.waitFor())
        }
        generate("authority", "-ext", "bc:c")
        generate("server", "-ext", san, "-signer", "authority")
        val all = KeyStore.getInstance("PKCS12")
        file.inputStream().use { all.load(it, PASSWORD) }
        fun store() = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        val keys = store().apply {
            setKeyEntry("server", all.getKey("server", PASSWORD), PASSWORD, all.getCertificateChain("server"))
        }
        val authority = store().apply { setCertificateEntry("authority", all.getCertificate("authority")) }
        return keys to authority
    }

    /** Runs [request] against a socket that reads one ClientHello and hangs up. */
    private fun groupsOf(request: (String) -> Unit): List<Int> {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val hello = CompletableFuture.supplyAsync {
                server.accept().use { supportedGroups(DataInputStream(it.getInputStream())) }
            }
            // Fails, since nothing answers, and the SDK retries for a while. Only
            // what it sent matters, so don't wait for it.
            thread(isDaemon = true) { runCatching { request("https://127.0.0.1:${server.localPort}/") } }
            return hello.get(10, TimeUnit.SECONDS)
        }
    }

    /** The key exchanges a ClientHello offers (RFC 8446, 4.2.7). */
    private fun supportedGroups(input: DataInputStream): List<Int> {
        assertEquals("handshake record", 22, input.readUnsignedByte())
        input.readUnsignedShort()
        val hello = ByteBuffer.wrap(ByteArray(input.readUnsignedShort()).also(input::readFully))
        fun u16() = hello.getShort().toInt() and 0xffff
        fun skip(count: Int) { hello.position(hello.position() + count) }
        skip(4 + 2 + 32) // handshake header, version, random
        skip(hello.get().toInt() and 0xff) // session id
        skip(u16()) // cipher suites
        skip(hello.get().toInt() and 0xff) // compression methods
        val end = u16() + hello.position()
        while (hello.position() < end) {
            val type = u16()
            val length = u16()
            if (type != SUPPORTED_GROUPS) {
                skip(length)
                continue
            }
            val groupsEnd = u16() + hello.position()
            return buildList {
                while (hello.position() < groupsEnd) add(u16())
            }
        }
        return emptyList()
    }

    private companion object {
        const val SUPPORTED_GROUPS = 10
        const val X25519 = 0x001d
        const val X25519_MLKEM768 = 0x11ec
        val PASSWORD = "nectar-test".toCharArray()
    }
}
