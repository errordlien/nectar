import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
}

// Screen code shared with the Android app (app/ builds the same folder). Only
// what both platforms have goes there: no java.awt, no android.*.
sourceSets {
    main { kotlin.srcDir(rootDir.resolve("../ui/src/main/kotlin")) }
    test { kotlin.srcDir(rootDir.resolve("../ui/src/test/kotlin")) }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":media"))
    implementation(project(":update"))
    implementation(compose.desktop.currentOs)
    implementation(libs.cmp.material3)
    implementation(libs.cmp.material.icons.extended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.zxing.core)
    implementation(libs.compose.media.player) {
        // Only for its file dialogs, which Nectar doesn't use, and newer than the
        // JNA the Matrix SDK's bindings need.
        exclude(group = "net.java.dev.jna")
        exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-test-jvm")
    }
    // DPAPI (Crypt32) for the session store on Windows.
    implementation(libs.jna.platform)
    testImplementation(libs.junit)
}

tasks.test {
    // These run on CI's Windows machine, where the log is all there is to go by.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}

// What people see, like "0.0.1" or "0.0.1-nightly.133". CI passes it, with a build
// number (up to 65535) that rises with every build, whatever the version says.
val desktopVersion = providers.gradleProperty("nectar.desktopVersion").getOrElse(libs.versions.nectar.get())
val desktopBuild = providers.gradleProperty("nectar.desktopBuild").getOrElse("0")

// "nightly" or "stable" turns on in-app updates from that release; only
// release.yml sets it, so PR and local builds never replace themselves.
val updateChannel = providers.gradleProperty("nectar.updateChannel").getOrElse("")

compose.desktop {
    application {
        mainClass = "app.nectar.desktop.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Xss4m")
        jvmArgs += listOf("-Dnectar.version=$desktopVersion", "-Dnectar.build=$desktopBuild", "-Dnectar.update.channel=$updateChannel")

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Nectar"
            packageVersion = desktopVersion.substringBefore('-')
            description = "Nectar: one inbox for Matrix and your bridged chats"
            vendor = "Nectar"
            copyright = "AGPL-3.0"
            licenseFile.set(rootDir.resolve("../LICENSE"))
            // The JNA + Rust SDK + HttpServer mix needs more than jlink's guess; all
            // modules costs ~40 MB but can't miss one at runtime.
            includeAllModules = true
            // matrix_sdk_ffi.dll goes in resources/windows-x64 (built by CI, not committed).
            appResourcesRootDir.set(layout.projectDirectory.dir("resources"))

            windows {
                menu = true
                menuGroup = "Nectar"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Fixed forever: lets a newer MSI upgrade an installed one in place.
                upgradeUuid = "5c0f5b8e-7f43-4a8e-9d0b-6a3e2b1d9c47"
                iconFile.set(layout.projectDirectory.file("icons/nectar.ico"))
            }
        }

        buildTypes.release.proguard {
            // JNA and UniFFI find classes by reflection.
            isEnabled = false
        }
    }
}

// Windows Installer needs a different version for every build, or it refuses to
// install one 0.0.1 build over another. It accepts a fourth number for that;
// only the plugin's DSL doesn't, so it's set on the tasks.
afterEvaluate {
    listOf("packageMsi", "packageExe").forEach { name ->
        tasks.named<AbstractJPackageTask>(name) {
            packageVersion.set("${desktopVersion.substringBefore('-')}.$desktopBuild")
        }
    }
}
