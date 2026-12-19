package app.nectar.desktop

import java.io.File
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.TracingFileConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

/**
 * One-time native setup, the desktop counterpart of :core:matrix's Android
 * MatrixPlatform. Finds matrix_sdk_ffi.dll and starts the SDK's logging. On
 * Windows, rustls-platform-verifier uses the system certificate store
 * directly, so there's no JNI init as on Android.
 */
object DesktopPlatform {
    private const val LIBRARY = "matrix_sdk_ffi"

    /**
     * Points JNA at the folder holding the SDK library: the packaged app's
     * resources folder, or NECTAR_SDK_LIB_DIR when running from source.
     */
    fun locateNativeLibrary() {
        val candidates = listOfNotNull(
            System.getenv("NECTAR_SDK_LIB_DIR"),
            System.getProperty("compose.application.resources.dir"),
        ).filter { it.isNotBlank() }
        val existing = System.getProperty("jna.library.path").orEmpty()
        val path = (candidates + existing).filter { it.isNotBlank() }.joinToString(File.pathSeparator)
        System.setProperty("jna.library.path", path)
    }

    /** True if the SDK library is in one of the JNA search folders. */
    fun nativeLibraryPresent(): Boolean {
        val file = System.mapLibraryName(LIBRARY)
        return System.getProperty("jna.library.path").orEmpty()
            .split(File.pathSeparator)
            .any { it.isNotBlank() && File(it, file).isFile }
    }

    fun init(dirs: AppDirs, debug: Boolean) {
        initPlatform(
            TracingConfiguration(
                logLevel = if (debug) LogLevel.DEBUG else LogLevel.INFO,
                traceLogPacks = emptyList(),
                extraTargets = emptyList(),
                writeToStdoutOrSystem = debug,
                // Rotated, size-capped logs: %LOCALAPPDATA%\Nectar\logs.
                writeToFiles = TracingFileConfiguration(
                    path = dirs.logs.path,
                    filePrefix = "nectar",
                    fileSuffix = ".log",
                    maxTotalSizeBytes = 50uL * 1024uL * 1024uL,
                    maxAgeSeconds = 7uL * 24uL * 60uL * 60uL,
                ),
                sentryConfig = null,
            ),
            false,
        )
    }
}
