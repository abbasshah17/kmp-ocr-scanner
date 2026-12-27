plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "dev.ocrscanner"
    // Compose 1.13 needs the 37.1 APIs.
    compileSdk { version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "dev.ocrscanner"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.compileSdk.get().toInt()
        versionCode = 1
        versionName = "0.1"
        // Phones are ARM; x86_64 is for the emulator.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    // Models are already dense binary data; leaving them uncompressed avoids unpacking cost.
    androidResources { noCompress += "onnx" }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
}
