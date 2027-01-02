plugins {
    alias(libs.plugins.androidLibrary)
}

// Google's Cast sender, apart from :core because it is the one proprietary
// dependency the app has: only the `play` flavor links this module, and the
// `foss` one F-Droid builds never sees it (stratus-app#288).
android {
    namespace = "dev.stratus.googlecast"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        minSdk = 29
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.play.services.cast)
    implementation(libs.androidx.mediarouter)
    implementation(libs.androidx.fragment)
    // Already in the APK through :ui; named here so casting can report what
    // it did, which is the only way to see a television's side.
    implementation(libs.sentry)
}
