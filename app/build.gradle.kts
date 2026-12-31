// Share GX6 — native Kotlin, no third-party app libraries (no AndroidX, no maps SDK,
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
        versionCode = 2
        versionName = "1.1"
    }

    // Two distribution flavours, same app:
    //  - github: in-app updater (checks GitHub Releases, downloads APK)
    //  - fdroid: updater compiled out (src/fdroid stub, no update
    //    network/install code), REQUEST_INSTALL_PACKAGES and the
    //    update-APK provider removed in the fdroid manifest overlay;
    //    updates come from F-Droid itself. INTERNET is kept in both:
    //    Android requires it for the local Wi-Fi sockets that are
    //    this app's core function.
    flavorDimensions += "distribution"
    productFlavors {
        create("github") { dimension = "distribution" }
        create("fdroid") { dimension = "distribution" }
    }

    // ApkProvider/UpdateLogic live in src/main (so run-tests.sh and
    // build-apk.sh keep their paths) but are updater-only: exclude
    // them from main and compile them only into the github flavour.
    sourceSets {
        named("main") {
            java.exclude("**/ApkProvider.kt", "**/UpdateLogic.kt")
        }
        named("github") {
            java.srcDir("src/main/java")
            java.include("**/ApkProvider.kt", "**/UpdateLogic.kt",
                "**/SelfUpdater.kt")
        }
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
