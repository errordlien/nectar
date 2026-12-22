package app.nectar.desktop.sdk

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.ClientBuildException
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

/**
 * Loads the real matrix_sdk_ffi library (built for this OS) through the
 * patched bindings. UniFFI checks every function's checksum when the library
 * loads, so this catches bindings and library from different SDK commits or
 * features. Runs only when NECTAR_SDK_LIB_DIR points at the library (CI
 * sets it after building the DLL); skipped otherwise.
 */
class NativeSdkSmokeTest {
    @Test
    fun loadsLibraryAndBuildsClient() {
        val dir = System.getenv("NECTAR_SDK_LIB_DIR")
        assumeTrue("NECTAR_SDK_LIB_DIR not set", !dir.isNullOrBlank())
        System.setProperty("jna.library.path", dir)

        initPlatform(
            TracingConfiguration(LogLevel.WARN, emptyList(), emptyList(), true, null, null),
            false,
        )
        val store = Files.createTempDirectory("nectar-smoke").toFile()
        try {
            runBlocking {
                // No server needed: a fixed homeserver URL and no sliding sync
                // discovery. Exercises the async (Rust future) path too.
                suspend fun open(key: ByteArray) = ClientBuilder()
                    .sqliteStore(
                        SqliteStoreBuilder(dataPath = store.resolve("data").path, cachePath = store.resolve("cache").path).key(key),
                    )
                    .homeserverUrl("https://matrix.invalid")
                    .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.NONE)
                    .build()
                val key = ByteArray(32) { 7 }
                open(key).run { homeserver(); close() }
                // The stores are encrypted: the same key opens them again, another doesn't.
                open(key).close()
                assertThrows(ClientBuildException::class.java) { runBlocking { open(ByteArray(32) { 8 }) } }
            }
        } finally {
            store.deleteRecursively()
        }
    }
}
