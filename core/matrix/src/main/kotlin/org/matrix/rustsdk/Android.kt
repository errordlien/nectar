package org.matrix.rustsdk

import android.content.Context

/**
 * JNI entry point exported by libmatrix_sdk_ffi.so (`Java_org_matrix_rustsdk_Android_init`).
 * It stores the JavaVM and sets up rustls-platform-verifier so HTTPS uses the
 * Android system trust store. Package and name must match the native symbol.
 */
object Android {
    @JvmStatic
    external fun init(context: Context)
}
