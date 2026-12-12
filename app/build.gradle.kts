plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.infinity.cam"
    compileSdk = 34
    defaultConfig { applicationId = "com.infinity.cam"; minSdk = 29; targetSdk = 34; versionCode = 2; versionName = "0.2" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("com.google.zxing:core:3.5.3") }
