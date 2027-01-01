/*
 * The shared Matrix layer. Compiles the Android module's sources directly, so
 * desktop and Android can't drift apart; only the few files that touch Android
 * APIs are left out and get desktop counterparts in :app.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

val shared = rootDir.resolve("../core/matrix/src")

sourceSets {
    main {
        kotlin.srcDir(shared.resolve("main/kotlin"))
        resources.srcDir(shared.resolve("main/resources"))
        kotlin.exclude(
            // Android Keystore session storage; desktop uses DPAPI.
            "app/nectar/core/matrix/KeystoreSessionStore.kt",
            // Android JNI init for rustls-platform-verifier; Windows needs none.
            "app/nectar/core/matrix/MatrixPlatform.kt",
            "org/matrix/rustsdk/**",
            "org/rustls/**",
        )
    }
    test {
        // The same pure-Kotlin unit tests run on the desktop JVM too.
        kotlin.srcDir(shared.resolve("test/kotlin"))
        resources.srcDir(shared.resolve("test/resources"))
    }
}

dependencies {
    api(project(":sdk"))
    // Built into Android; a library on the desktop JVM.
    api(libs.org.json)
    // Post-quantum TLS (net/PostQuantumTls). The same library as Android's.
    implementation(libs.conscrypt.openjdk)
    testImplementation(libs.junit)
}

tasks.test {
    // Lets PostQuantumTlsTest check the real SDK library too (set in the Windows build).
    System.getenv("NECTAR_SDK_LIB_DIR")?.let { environment("NECTAR_SDK_LIB_DIR", it) }
    inputs.property("sdkLibDir", providers.environmentVariable("NECTAR_SDK_LIB_DIR").orElse(""))
    // For LiveServerTest, which desktop/scripts/live-test.sh sets up.
    for (name in listOf("NECTAR_LIVE_STEP", "NECTAR_LIVE_DIR")) {
        System.getenv(name)?.let { environment(name, it) }
    }
}
