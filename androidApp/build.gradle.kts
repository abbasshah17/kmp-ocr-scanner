plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "dev.ocrscanner"
    compileSdk = libs.versions.android.compileSdk.get().toInt()
    defaultConfig {
        applicationId = "dev.ocrscanner"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.compileSdk.get().toInt()
        versionCode = 1
        versionName = "0.1"
        // Phones are ARM; x86_64 is for the emulator. Dropping the rest saves about 70 MB.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    // Models are already dense binary data; leaving them uncompressed avoids unpacking cost.
    androidResources { noCompress += "onnx" }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
}
