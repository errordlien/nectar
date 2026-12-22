package app.nectar.desktop.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the updater against a stand-in for GitHub, with files signed by the real release script. */
class UpdaterTest {
    @get:Rule val temp = TemporaryFolder()

    private val assets = mutableMapOf<String, ByteArray>()
    private var private = false
    private var released = true
    private val storageAuthHeaders = mutableListOf<String?>()
    private lateinit var github: HttpServer
    private lateinit var storage: HttpServer
    private val installs = mutableListOf<String>()
    private var token: String? = null

    @Before fun start() {
        storage = server { ex ->
            storageAuthHeaders += ex.requestHeaders.getFirst("Authorization")
            ex.reply(200, assets.getValue(ex.requestURI.path.removePrefix("/")))
        }
        github = server { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            val path = ex.requestURI.path
            when {
                auth != null && auth != "Bearer good" -> ex.reply(401)
                private && auth == null -> ex.reply(404)
                path == "/repos/me/app" -> ex.reply(200, "{}".toByteArray())
                path == "/repos/me/app/releases/tags/nightly" && released -> {
                    val list = assets.keys.joinToString { """{"name": "$it", "url": "http://127.0.0.1:${github.address.port}/asset/$it"}""" }
                    ex.reply(200, """{"html_url": "https://github.com/me/app/releases/nightly", "assets": [$list]}""".toByteArray())
                }
                path.startsWith("/asset/") -> {
                    ex.responseHeaders.add("Location", "http://127.0.0.1:${storage.address.port}/${path.removePrefix("/asset/")}")
                    ex.reply(302)
                }
                else -> ex.reply(404)
            }
        }
    }

    @After fun stop() {
        github.stop(0)
        storage.stop(0)
    }

    @Test fun downloadsVerifiesAndInstallsANewerBuild() = runBlocking {
        publish("1.0.10")
        val updater = updater("1.0.9")
        updater.check()
        val update = (updater.state.value as UpdateState.Ready).update
        assertEquals("1.0.10", update.version)
        assertEquals(MSI, update.msi.readText())
        assertTrue(updater.install())
        assertEquals(listOf("1.0.10"), installs)
    }

    @Test fun privateRepoNeedsAWorkingKeyAndNeverSendsItToStorage() = runBlocking {
        private = true
        publish("1.0.10")
        val updater = updater("1.0.9")
        updater.check()
        assertEquals(UpdateState.NeedsKey(rejected = false), updater.state.value)
        token = "bad"
        updater.check()
        assertEquals(UpdateState.NeedsKey(rejected = true), updater.state.value)
        token = "good"
        updater.check()
        assertTrue(updater.state.value is UpdateState.Ready)
        assertEquals(3, storageAuthHeaders.size)
        assertTrue(storageAuthHeaders.all { it == null })
    }

    @Test fun sameOrOlderBuildIsNotOffered() = runBlocking {
        publish("1.0.9")
        for (current in listOf("1.0.9", "1.0.10")) {
            val updater = updater(current)
            updater.check()
            assertEquals(UpdateState.UpToDate, updater.state.value)
        }
    }

    @Test fun releaseStillBeingBuiltIsNotAnError() = runBlocking {
        val updater = updater("1.0.9")
        assets["nectar.apk"] = ByteArray(1)
        updater.check()
        assertEquals(UpdateState.UpToDate, updater.state.value)
        released = false
        updater.check()
        assertEquals(UpdateState.UpToDate, updater.state.value)
    }

    @Test fun tamperedFilesAreRefused() = runBlocking {
        publish("1.0.10")
        val good = assets.toMap()

        assets["nectar-windows.msi"] = MSI.replace('a', 'b').toByteArray()
        assertRefused()

        assets.putAll(good)
        assets[UpdateManifest.ASSET] = good.getValue(UpdateManifest.ASSET).decodeToString().replace("1.0.10", "1.0.11").toByteArray()
        assertRefused()

        // Properly signed, but not by our key.
        assets.putAll(good)
        assertRefused(signer = "00".repeat(32))
    }

    @Test fun buildForAnotherChannelIsRefused() = runBlocking {
        publish("1.0.10", channel = "stable")
        assertRefused()
    }

    @Test fun updateChangedOnDiskAfterDownloadIsNotInstalled() = runBlocking {
        publish("1.0.10")
        val updater = updater("1.0.9")
        updater.check()
        (updater.state.value as UpdateState.Ready).update.msi.writeText("something else")
        assertFalse(updater.install())
        assertTrue(installs.isEmpty())
        assertTrue(updater.state.value is UpdateState.Failed)
        updater.check()
        assertTrue(updater.state.value is UpdateState.Ready)
    }

    @Test fun readyUpdateSurvivesAFailedCheckAndIsReplacedByANewerOne() = runBlocking {
        publish("1.0.10")
        val updater = updater("1.0.9")
        updater.check()
        val good = assets.toMap()
        assets[UpdateManifest.ASSET] = "{}".toByteArray()
        updater.check()
        assertEquals("1.0.10", (updater.state.value as UpdateState.Ready).update.version)
        assets.putAll(good)
        publish("1.0.11")
        updater.check()
        assertEquals("1.0.11", (updater.state.value as UpdateState.Ready).update.version)
        assertEquals(1, dir().listFiles()!!.count { it.name.endsWith(".msi") })
    }

    @Test fun installResultIsReadOnce() {
        val installer = WindowsInstaller(File("Nectar.exe"), temp.root)
        assertNull(installer.takeResult())
        File(temp.root, "result.txt").writeText("1.0.10 1603")
        assertEquals(InstallResult("1.0.10", 1603), installer.takeResult())
        assertNull(installer.takeResult())
    }

    @Test fun versionsCompareAsNumbers() {
        assertTrue(isNewer("1.0.100", "1.0.99"))
        assertTrue(isNewer("1.1.0", "1.0.999"))
        assertFalse(isNewer("1.0.9", "1.0.9"))
        assertFalse(isNewer("nonsense", "1.0.9"))
    }

    private suspend fun assertRefused(signer: String = signerSha256) {
        val updater = updater("1.0.9", signer)
        updater.check()
        assertTrue("was ${updater.state.value}", updater.state.value is UpdateState.Failed)
        assertFalse(updater.install())
        assertTrue(installs.isEmpty())
    }

    private fun dir() = File(temp.root, "updates")

    private fun updater(current: String, signer: String = signerSha256) = Updater(
        currentVersion = current,
        channel = "nightly",
        releases = GitHubReleases("me/app", { token }, "http://127.0.0.1:${github.address.port}"),
        installer = object : Installer {
            override fun start(msi: File, version: String) { installs += version }
            override fun takeResult(): InstallResult? = null
        },
        signerSha256 = signer,
        dir = dir(),
    )

    private fun publish(version: String, channel: String = "nightly") {
        val folder = temp.newFolder()
        val msi = File(folder, "nectar-windows.msi").apply { writeText(MSI) }
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path,
            System.getProperty("nectar.test.signer"), msi.path, version, channel,
        ).redirectErrorStream(true).redirectOutput(File(folder, "out.log")).apply {
            environment()["NECTAR_KEYSTORE_BASE64"] = Base64.getEncoder().encodeToString(keystore.readBytes())
            environment()["NECTAR_KEYSTORE_PASSWORD"] = PASSWORD
            environment()["NECTAR_KEY_PASSWORD"] = PASSWORD
            environment()["NECTAR_KEY_ALIAS"] = "test"
        }.start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(File(folder, "out.log").readText(), 0, process.exitValue())
        listOf(msi.name, UpdateManifest.ASSET, UpdateManifest.SIGNATURE_ASSET).forEach { assets[it] = File(folder, it).readBytes() }
    }

    private fun server(handler: (HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> ex.use(handler) }
            start()
        }

    private fun HttpExchange.reply(code: Int, body: ByteArray = ByteArray(0)) {
        sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) responseBody.write(body)
    }

    companion object {
        private const val PASSWORD = "testing"
        private const val MSI = "pretend this is an installer"

        @get:ClassRule @JvmStatic val keys = TemporaryFolder()
        private lateinit var keystore: File
        private lateinit var signerSha256: String

        @BeforeClass @JvmStatic fun makeKey() {
            keystore = File(keys.root, "test.p12")
            val keytool = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-keystore", keystore.path,
                "-storetype", "PKCS12", "-storepass", PASSWORD, "-alias", "test", "-keyalg", "RSA", "-dname", "CN=Test",
            ).redirectErrorStream(true).start()
            val output = keytool.inputStream.readBytes().decodeToString()
            assertEquals(output, 0, keytool.waitFor())
            val cert = KeyStore.getInstance(keystore, PASSWORD.toCharArray()).getCertificate("test")
            signerSha256 = MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHex()
        }
    }
}
