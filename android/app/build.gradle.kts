plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.remotepad.app"
    compileSdk = 35
    defaultConfig { applicationId = "com.remotepad.app"; minSdk = 26; targetSdk = 35; versionCode = 3; versionName = "1.2"; testInstrumentationRunner = "com.remotepad.app.SmokeInstrumentation" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
