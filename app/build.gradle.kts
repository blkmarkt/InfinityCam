plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.infinity.cam"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.infinity.cam"; minSdk = 29; targetSdk = 34; versionCode = 3; versionName = "0.3"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.opencv:opencv:4.9.0")
}
