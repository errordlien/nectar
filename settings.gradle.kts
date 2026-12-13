pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Kotlin half of rustls-platform-verifier, used by matrix-rust-sdk for TLS.
        // Vendored; see third_party/README.md.
        maven(rootDir.resolve("third_party/maven")) {
            content { includeGroup("rustls") }
        }
    }
}

rootProject.name = "nectar"

include(":app")
include(":core:matrix")
