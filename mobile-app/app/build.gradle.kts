plugins {
    id("com.android.application")
}

// FCM is optional for offline development. Only enable it for a configured
// Firebase Android app; the framework build uses the same notification sync.
val hasFirebase = file("google-services.json").isFile
if (hasFirebase) apply(plugin = "com.google.gms.google-services")

// Supabase + backend pointers come from gitignored local.properties when
// present (same project as desktop + Master Panel); defaults keep the app
// working for anyone who clones without local secrets.
val localProps = java.util.Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localProp(key: String, default: String): String =
    (localProps.getProperty(key) ?: default).trim()
fun String.asBuildConfig(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "app.slash.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.slash.mobile"
        minSdk = 28 // Android 9 (DroidPod floor); screenshots need API 30+ at runtime
        targetSdk = 34
        versionCode = 61
        versionName = "0.2.56"
        buildConfigField("String", "SUPABASE_URL",
            localProp("SUPABASE_URL", "https://kqbfnabndobetpiwrqpv.supabase.co").asBuildConfig())
        buildConfigField("String", "SUPABASE_ANON_KEY",
            localProp("SUPABASE_PUBLISHABLE_KEY", "sb_publishable_eazeLlWnOXrUP-MeK4ImTA_HAommJJa").asBuildConfig())
        buildConfigField("String", "BACKEND_URL",
            localProp("BACKEND_URL", "https://openslash-backend-2en2.onrender.com").asBuildConfig())
    }

    buildFeatures {
        buildConfig = true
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
    if (hasFirebase) {
        sourceSets.getByName("main").java.srcDir("src/fcm/java")
        sourceSets.getByName("debug").manifest.srcFile("src/fcm/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/fcm/AndroidManifest.xml")
    }
}

dependencies {
    implementation(project(":mobile-agent"))
    if (hasFirebase) implementation("com.google.firebase:firebase-messaging:24.1.2")
}
