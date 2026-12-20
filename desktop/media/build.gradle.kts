/*
 * Media helpers for the desktop app that need no UI: Ogg/Opus voice
 * recording and playback (Concentus, pure Java) and KLIPY GIF search.
 * Kept out of :app so they compile and test without Compose.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(libs.concentus)
    implementation(libs.org.json)
    testImplementation(libs.junit)
}
