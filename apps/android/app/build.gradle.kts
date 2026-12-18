plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.portraitcoach.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.portraitcoach.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 17
        versionName = "0.17.0"
        val origin = providers.gradleProperty("portraitCoachOrigin").orElse("http://127.0.0.1:8000").get()
        require(origin == "http://127.0.0.1:8000" || Regex("https://[a-zA-Z0-9.-]+(:[0-9]+)?").matches(origin))
        buildConfigField("String", "API_ORIGIN", "\"$origin\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    implementation("com.google.mlkit:pose-detection:18.0.0-beta5")
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in unit tests; the real artifact keeps JSON round-trips testable.
    testImplementation("org.json:json:20240303")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
}
