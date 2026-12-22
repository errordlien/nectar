// Nectar for Windows (and other desktops): a separate Gradle build so it needs
// no Android SDK. Run it with the root wrapper: ../gradlew -p desktop <task>.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
    }
    versionCatalogs {
        create("libs") { from(files("../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "nectar-desktop"

// matrix-rust-sdk's Kotlin bindings, compiled for the JVM.
include(":sdk")
// :core:matrix's sources, shared with Android (minus a few Android-only files).
include(":core")
// Pure-JVM media helpers (Ogg/Opus voice, GIF search), unit-tested without Compose.
include(":media")
// In-app updates (check, verify, install), also UI-free and unit-tested.
include(":update")
// The Compose Multiplatform desktop app.
include(":app")
