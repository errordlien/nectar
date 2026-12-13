plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.nectar.core.matrix"
    compileSdk = 37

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

    testImplementation(libs.junit)
}
