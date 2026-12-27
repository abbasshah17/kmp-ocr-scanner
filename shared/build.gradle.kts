plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    android {
        namespace = "dev.ocrscanner.shared"
        // Compose 1.13 needs the 37.1 APIs.
        compileSdk { version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = 1 } }
        minSdk = libs.versions.android.minSdk.get().toInt()
        androidResources { enable = true }
    }
    // Desktop JVM target: runs the real models in tests, without a phone.
    jvm()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.resources)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        // ONNX Runtime has the same Java API on Android and desktop, so both share this code.
        val ortJvmMain = create("ortJvmMain") {
            dependsOn(commonMain.get())
            dependencies { compileOnly(libs.onnxruntime.jvm) }
        }
        androidMain {
            dependsOn(ortJvmMain)
            dependencies {
                implementation(libs.activity.compose)
                implementation(libs.camera.camera2)
                implementation(libs.camera.lifecycle)
                implementation(libs.camera.view)
                implementation(libs.onnxruntime.android)
                implementation(libs.mlkit.barcode)
                implementation(libs.mlkit.text)
            }
        }
        // Draws the real screen on a computer, with a pretend camera.
        jvmTest.dependencies {
            implementation(libs.compose.ui.test)
        }
        jvmMain {
            dependsOn(ortJvmMain)
            dependencies {
                implementation(libs.onnxruntime.jvm)
                implementation(libs.zxing.core)
            }
        }
    }
}

compose.resources {
    packageOfResClass = "dev.ocrscanner.resources"
}
