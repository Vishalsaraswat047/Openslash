// OpenSlash mobile-agent: on-device phone_* executor (Java, framework-only —
// no AndroidX dependencies, mirroring DroidPod's no-Gradle philosophy).
// Built as a LIBRARY consumed by :app (see ../app/build.gradle.kts); the
// manual `build-apk.ps1` at the project root compiles the same sources
// directly with javac + aapt2 + d8, no Gradle download required.
plugins {
    id("com.android.library")
}

android {
    namespace = "app.slash.mobile.agent"
    compileSdk = 34

    defaultConfig {
        minSdk = 28 // Android 9 (DroidPod floor); screenshots need API 30+ at runtime
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    // Intentionally empty: android.jar only (org.json ships with the platform).
}
