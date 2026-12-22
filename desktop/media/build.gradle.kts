/*
 * Media helpers for the desktop app that need no UI: Ogg/Opus voice
 * recording and playback (Concentus, pure Java), KLIPY GIF search, and the
 * local web server behind the call window.
 * Kept out of :app so they compile and test without Compose.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

/** Element Call ships as an Android library; only the web page inside it is needed. */
val elementCall: Configuration by configurations.creating { isTransitive = false }

dependencies {
    elementCall(variantOf(libs.element.call) { artifactType("aar") })
    api(libs.concentus)
    implementation(libs.org.json)
    implementation(libs.jna)
    testImplementation(libs.junit)
}

tasks.processResources {
    from({ elementCall.map(::zipTree) }) {
        include("assets/element-call/**")
        // Debugging aids, bigger than the page itself.
        exclude("**/*.map")
        eachFile { path = path.removePrefix("assets/") }
        includeEmptyDirs = false
    }
}
