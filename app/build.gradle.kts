// GX6 Share — native Kotlin, no third-party app libraries (no AndroidX, no maps SDK,
// no analytics). Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.geniusx6.gx6share"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.geniusx6.gx6share"
        minSdk = 26          // Android 8.0+
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Deliberately empty of third-party app libraries. The Kotlin
    // standard library (Apache-2.0) is bundled by the Kotlin compiler;
    // see THIRD-PARTY-LICENSES.md.
}
