plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Google (FCM) push settings, read from the Firebase console's
 * google-services.json: `app/google-services.json` if present, else the
 * NECTAR_GOOGLE_SERVICES_JSON environment variable (a CI secret). We read it
 * here instead of applying the google-services plugin so that a build
 * without it still works: the app just falls back to UnifiedPush.
 * None of these values are secret; they ship inside every APK.
 */
data class FirebaseConfig(val projectId: String, val appId: String, val apiKey: String, val senderId: String)

fun firebaseConfig(packageName: String): FirebaseConfig? {
    val text = file("google-services.json").takeIf { it.isFile }?.readText()
        ?: System.getenv("NECTAR_GOOGLE_SERVICES_JSON")?.takeIf { it.isNotBlank() }
        ?: return null
    val root = groovy.json.JsonSlurper().parseText(text) as Map<*, *>
    val project = root["project_info"] as? Map<*, *> ?: return null
    val client = (root["client"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().firstOrNull {
        val info = it["client_info"] as? Map<*, *>
        (info?.get("android_client_info") as? Map<*, *>)?.get("package_name") == packageName
    } ?: error("google-services.json has no Android app with package name $packageName")
    val appId = (client["client_info"] as Map<*, *>)["mobilesdk_app_id"] as String
    val apiKey = ((client["api_key"] as List<*>).first() as Map<*, *>)["current_key"] as String
    return FirebaseConfig(
        projectId = project["project_id"] as String,
        appId = appId,
        apiKey = apiKey,
        senderId = project["project_number"].toString(),
    )
}

fun String.quoted() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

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
        versionName = providers.gradleProperty("nectar.versionName").orNull ?: libs.versions.nectar.get()

        val firebase = firebaseConfig("app.nectar")
        buildConfigField("String", "FCM_PROJECT_ID", (firebase?.projectId ?: "").quoted())
        buildConfigField("String", "FCM_APP_ID", (firebase?.appId ?: "").quoted())
        buildConfigField("String", "FCM_API_KEY", (firebase?.apiKey ?: "").quoted())
        buildConfigField("String", "FCM_SENDER_ID", (firebase?.senderId ?: "").quoted())
        // Default Google push gateway (Sygnal). Empty means "the homeserver's
        // own /_matrix/push/v1/notify". Users can still change it in the app.
        val gateway = providers.gradleProperty("nectar.fcmGateway").orNull
            ?: System.getenv("NECTAR_FCM_GATEWAY")?.takeIf { it.isNotBlank() }
            ?: ""
        buildConfigField("String", "FCM_GATEWAY", gateway.quoted())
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
            // Phones and tablets are ARM. x86 is for emulators and PCs, which
            // debug builds still cover, and would double the download.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    // Screen code shared with the Windows app (desktop/app builds the same folder).
    sourceSets.getByName("main").kotlin.directories.add(rootDir.resolve("ui/src/main/kotlin").path)
    sourceSets.getByName("test").kotlin.directories.add(rootDir.resolve("ui/src/test/kotlin").path)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        // Element Call's source maps: megabytes nobody on a phone will read.
        ignoreAssetsPatterns += "!*.map"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:matrix"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    // Matrix calls: Element Call's web app (in the APK's assets) and the bridge to it.
    implementation(libs.androidx.webkit)
    implementation(libs.element.call)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.sharetarget)
    implementation(libs.unifiedpush.connector)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.androidx.fragment)
    implementation(libs.zxing.core)
    // Taking photos and videos in a chat (ui/conversation/CameraScreen).
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)
    // Playing videos and GIFs (ui/media/VideoPlayer).
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.ui.compose)
    // Translating messages on the phone (translation/).
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.language.id)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
}
