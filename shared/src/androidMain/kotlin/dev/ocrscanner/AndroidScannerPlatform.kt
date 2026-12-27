package dev.ocrscanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Point
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.InferenceEngine
import dev.ocrscanner.ocr.ModelFile
import dev.ocrscanner.ocr.OnnxEngine
import dev.ocrscanner.scan.CodeReader
import dev.ocrscanner.scan.ScannedCode
import dev.ocrscanner.scan.TextLine
import dev.ocrscanner.scan.TextReader
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

class AndroidScannerPlatform(private val context: Context) : ScannerPlatform {
    override val inferenceEngine: InferenceEngine = OnnxEngine { extractModel(it) }

    override fun codeReader(): CodeReader = MlKitCodeReader()

    override fun builtInTextReader(): TextReader = MlKitTextReader()

    override suspend fun decodeImage(bytes: ByteArray): RgbImage = withContext(Dispatchers.Default) {
        checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Unreadable image" }.toRgbImage()
    }

    override fun toImageBitmap(image: RgbImage): ImageBitmap = image.toBitmap().asImageBitmap()

    @Composable
    override fun CameraPreview(modifier: Modifier, onFrame: (() -> RgbImage) -> Unit) = CameraXPreview(modifier, onFrame)

    /** ONNX Runtime needs a real file, and assets live inside the APK. Copies again after an app update. */
    private suspend fun extractModel(model: ModelFile): String = withContext(Dispatchers.IO) {
        val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val folder = File(context.noBackupFilesDir, "models")
        val target = File(folder, "$updated-${model.fileName}")
        if (!target.exists()) {
            folder.mkdirs()
            folder.listFiles { file -> file.name.endsWith(model.fileName) }?.forEach { it.delete() }
            // Write then rename, so a copy that was cut short is never mistaken for a full model.
            val partial = File(folder, "${target.name}.part")
            context.assets.open("$ASSET_FOLDER/${model.fileName}").use { input ->
                partial.outputStream().use { input.copyTo(it) }
            }
            check(partial.renameTo(target)) { "Couldn't store ${model.fileName}" }
        }
        target.path
    }

    private companion object {
        const val ASSET_FOLDER = "composeResources/dev.ocrscanner.resources/files"
    }
}

internal fun Bitmap.toRgbImage(): RgbImage {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return RgbImage(width, height, pixels)
}

internal fun Bitmap.rotated(degrees: Int): Bitmap =
    if (degrees == 0) this
    else Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

private fun RgbImage.toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

private fun RgbImage.toInputImage(): InputImage = InputImage.fromBitmap(toBitmap(), 0)

private fun Array<Point>.toQuad(): Quad? {
    if (size != 4) return null
    val (a, b, c, d) = map { PointF(it.x.toFloat(), it.y.toFloat()) }
    return Quad(a, b, c, d)
}

private class MlKitTextReader : TextReader {
    override val name = "ML Kit"
    private val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun read(image: RgbImage): List<TextLine> {
        val input = withContext(Dispatchers.Default) { image.toInputImage() }
        return client.process(input).await().textBlocks.flatMap { it.lines }.mapNotNull { line ->
            line.cornerPoints?.toQuad()?.let { TextLine(line.text, line.confidence, it) }
        }
    }

    override suspend fun close() = client.close()
}

private class MlKitCodeReader : CodeReader {
    private val client = BarcodeScanning.getClient()

    override suspend fun read(image: RgbImage): List<ScannedCode> {
        val input = withContext(Dispatchers.Default) { image.toInputImage() }
        return client.process(input).await().mapNotNull { code ->
            code.rawValue?.let { ScannedCode(it, formatName(code.format), code.cornerPoints?.toQuad()) }
        }
    }

    override suspend fun close() = client.close()

    private fun formatName(format: Int) = when (format) {
        Barcode.FORMAT_QR_CODE -> "QR"
        Barcode.FORMAT_AZTEC -> "Aztec"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        Barcode.FORMAT_CODE_128 -> "Code 128"
        Barcode.FORMAT_CODE_39 -> "Code 39"
        Barcode.FORMAT_CODE_93 -> "Code 93"
        Barcode.FORMAT_CODABAR -> "Codabar"
        Barcode.FORMAT_ITF -> "ITF"
        else -> "Barcode"
    }
}

/** ML Kit tasks can't be cancelled, but the caller stops waiting for them. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
    addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
}
