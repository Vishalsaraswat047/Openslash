// OpenSlash mobile — root build. AGP 8.5.x + Gradle 8.7+ (Android Studio
// bundles this pairing; `gradle wrapper` regenerates the wrapper).
// No network needed for the manual build: see build-apk.ps1 in this folder.
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("com.google.gms.google-services") version "4.4.2" apply false
}
