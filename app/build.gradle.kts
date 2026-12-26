plugins { id("com.android.application") }

android {
    namespace = "com.framescout"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.framescout"
        minSdk = 30 // first version where zoom ratios below 1x reach the ultra-wide lens
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") } // phones only; each extra kind adds about 9 MB
    }
    buildTypes {
        // shortcut: signed with the debug key so it installs over a debug build, use a key of your own before sharing the app
        release { signingConfig = signingConfigs.getByName("debug") }
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.1")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    testImplementation("junit:junit:4.13.2")
}
