plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.nectar"
    compileSdk {
        // Compose 1.13 requires the Android 17 QPR1 (37.1) SDK.
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.nectar"
        minSdk = 26
        targetSdk = 37
        // CI passes -Pnectar.versionCode / -Pnectar.versionName so every
        // published APK installs over the previous one.
        versionCode = providers.gradleProperty("nectar.versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("nectar.versionName").orNull ?: "0.1.0"
    }

    // Release signing comes from the environment (CI secrets), never from the
    // repo. Without it, assembleRelease still works but the APK is unsigned.
    val keystoreFile = System.getenv("NECTAR_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("NECTAR_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NECTAR_KEY_ALIAS")
                keyPassword = System.getenv("NECTAR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (keystoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:matrix"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.sharetarget)
    implementation(libs.unifiedpush.connector)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
}
