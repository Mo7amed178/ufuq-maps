plugins {
    alias(libs.plugins.android.application)
}

// Test copy "Ufuq Dev" (./gradlew assembleDebug -Pdev, see install-dev.sh): its own app id,
// so it installs beside the real app and tests never touch the real app or its settings.
val dev = project.hasProperty("dev")

android {
    namespace = "com.mj.osmdrive"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = if (dev) "com.mj.osmdrive.dev" else "com.mj.osmdrive"
        minSdk = 26
        targetSdk = 36
        // -Prun=N: version 0.1.N. Each release needs a higher number, or it won't install as an update.
        val run = (project.findProperty("run") as String?)?.toIntOrNull()
        versionCode = if (run != null) 100 + run else 1
        versionName = (if (run != null) "0.1.$run" else "0.1") + (if (dev) "-dev" else "")
        manifestPlaceholders["appLabel"] = if (dev) "@string/app_name_dev" else "@string/app_name"
        // Dev: same icon with a small orange DEV badge (easy to tell apart in the car).
        manifestPlaceholders["appIcon"] = if (dev) "@mipmap/ic_launcher_dev" else "@mipmap/ic_launcher"
        manifestPlaceholders["appRoundIcon"] = if (dev) "@mipmap/ic_launcher_round_dev" else "@mipmap/ic_launcher_round"

        // Where the app gets the map file (map.json and the files it names). -PmapUrl=...: somewhere else, for tests.
        val mapUrl = project.findProperty("mapUrl") as String? ?: "https://github.com/Mo7amed178/ufuq-maps/releases/download/map"
        buildConfigField("String", "MAP_URL", "\"$mapUrl\"")
    }

    // GitHub Actions: sign with the same key as the copy on the phone, so its APK installs as an update.
    System.getenv("OSM_KEYSTORE")?.let { path ->
        signingConfigs.getByName("debug") {
            storeFile = file(path)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.maplibre.android)
    implementation(libs.androidx.work)
    implementation(libs.androidx.car.app)
}
