package dev.ocrscanner

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** The app's single screen. Swift passes in its ONNX Runtime implementation. */
fun MainViewController(runtime: OnnxRuntimeBridge): UIViewController {
    val platform = IosScannerPlatform(runtime)
    return ComposeUIViewController { App(platform) }
}
