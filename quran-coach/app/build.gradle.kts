// Module-level build file. Versions are intentionally left as TODO: use the current stable ones.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.qurancoach"
    compileSdk = 35 // bump to current

    defaultConfig {
        applicationId = "com.example.qurancoach"
        minSdk = 26
        targetSdk = 35
    }
    buildFeatures { compose = true }
    // keep model + corpus uncompressed so they can be memory-mapped / read fast
    androidResources { noCompress += listOf("onnx", "tsv") }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:TODO_LATEST")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:TODO_LATEST")
    implementation("androidx.activity:activity-compose:TODO_LATEST")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:TODO_LATEST")
    implementation(platform("androidx.compose:compose-bom:TODO_LATEST"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
}

/*  AndroidManifest.xml needs:
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    and <activity android:name=".ui.MainActivity" android:exported="true"> with the MAIN/LAUNCHER intent filter. */
