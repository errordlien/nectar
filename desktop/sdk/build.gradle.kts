import java.util.zip.ZipFile

/*
 * matrix-rust-sdk ships Kotlin bindings only inside the Android AAR, but its
 * sources jar holds the exact UniFFI-generated Kotlin. That code is plain
 * JNA, apart from choosing Android's SystemCleaner on new Android versions, so
 * we patch that to java.lang.ref.Cleaner and compile it for the JVM. The
 * native half (matrix_sdk_ffi.dll) is built from the same matrix-rust-sdk
 * commit by .github/workflows/windows.yml, so the UniFFI checksums match.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // Generated code: don't drown real warnings.
        suppressWarnings.set(true)
    }
}

val sdkSources: Configuration = configurations.create("sdkSources") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    sdkSources(variantOf(libs.matrix.rust.sdk.sources) { classifier("sources"); artifactType("jar") })
    api(libs.jna)
    api(libs.kotlinx.coroutines.core)
}

// Unpacks the SDK's generated Kotlin and makes it JVM-ready: drops the Android
// imports and @RequiresApi lines (left blank so line numbers match upstream) and
// swaps Android's SystemCleaner for the JDK's Cleaner. If an SDK bump brings
// other Android calls, compiling this module fails and points at them.
val extractSdkSources = tasks.register<Sync>("extractSdkSources") {
    // Resolved while configuring (one small jar); the configuration cache keeps it.
    from(zipTree(sdkSources.singleFile)) {
        include("main/**/*.kt")
        eachFile { path = path.removePrefix("main/") }
        includeEmptyDirs = false
        filter { line ->
            when {
                line == "import android.os.Build" -> ""
                line == "import androidx.annotation.RequiresApi" -> ""
                line.startsWith("@RequiresApi(Build.VERSION_CODES.") -> ""
                else -> line
                    .replace("Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE", "true")
                    .replace("android.system.SystemCleaner.cleaner()", "java.lang.ref.Cleaner.create()")
            }
        }
    }
    into(layout.buildDirectory.dir("generated/sdk"))
}

sourceSets.main {
    kotlin.srcDir(extractSdkSources)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // Pass the library location through to the smoke test.
    System.getenv("NECTAR_SDK_LIB_DIR")?.let { environment("NECTAR_SDK_LIB_DIR", it) }
    inputs.property("sdkLibDir", providers.environmentVariable("NECTAR_SDK_LIB_DIR").orElse(""))
}
