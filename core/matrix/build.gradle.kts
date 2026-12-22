plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nectar.core.matrix"
    compileSdk {
        // Compose 1.13 requires the Android 17 QPR1 (37.1) SDK.
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // `api` so :app can see Client/Session types without re-declaring the SDK.
    api(libs.matrix.rust.sdk)
    implementation(libs.kotlinx.coroutines.android)
    // Post-quantum TLS (net/PostQuantumTls).
    implementation(libs.conscrypt.android)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
