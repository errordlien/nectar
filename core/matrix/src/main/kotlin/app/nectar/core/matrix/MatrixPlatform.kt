package app.nectar.core.matrix

import android.content.Context
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

/** One-time, per-process native setup. Must run before any Client is built. */
object MatrixPlatform {
    @Volatile private var initialised = false

    @Synchronized
    fun init(context: Context, debug: Boolean) {
        if (initialised) return
        // JNA loads the library for the UniFFI calls, but JNI symbol lookup for
        // Android.init needs it registered through System.loadLibrary too.
        System.loadLibrary("matrix_sdk_ffi")
        org.matrix.rustsdk.Android.init(context.applicationContext)
        initPlatform(
            TracingConfiguration(
                if (debug) LogLevel.DEBUG else LogLevel.WARN,
                emptyList(),
                emptyList(),
                true, // write to logcat
                null,
                null,
            ),
            false,
        )
        initialised = true
    }
}
