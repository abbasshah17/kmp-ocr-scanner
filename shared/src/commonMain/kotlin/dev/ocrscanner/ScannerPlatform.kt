package dev.ocrscanner

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.InferenceEngine
import dev.ocrscanner.scan.CodeReader
import dev.ocrscanner.scan.TextReader

/** Everything the shared app needs from the phone. */
interface ScannerPlatform {
    val inferenceEngine: InferenceEngine

    fun codeReader(): CodeReader

    /** The phone's own OCR, used as the baseline for the shipped model. */
    fun builtInTextReader(): TextReader

    suspend fun decodeImage(bytes: ByteArray): RgbImage

    fun toImageBitmap(image: RgbImage): ImageBitmap

    /**
     * Shows the live camera scaled to fit, and offers upright frames to [onFrame] on a background thread.
     * Converting a frame costs megabytes, so it only happens if [onFrame] calls the function it is given,
     * which it must do before returning.
     */
    @Composable
    fun CameraPreview(modifier: Modifier, onFrame: (() -> RgbImage) -> Unit)
}
