/*
 * In-app updates for the installed Windows app: finds a newer build on the
 * GitHub release, checks its signature and hands the MSI to Windows.
 * No UI and no Matrix here, so it compiles and tests on its own.
 */
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.org.json)
    testImplementation(libs.junit)
}

tasks.test {
    // The tests sign with the same script the release workflow runs.
    val signer = rootDir.resolve("../.github/scripts/SignUpdate.java")
    inputs.file(signer)
    systemProperty("nectar.test.signer", signer.canonicalPath)
}
