package dev.ocrscanner.scan

import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import kotlin.time.Duration
import kotlin.time.measureTimedValue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class TextLine(val text: String, val confidence: Float, val box: Quad)

data class ScannedCode(val value: String, val format: String, val box: Quad?)

data class ScanResult(
    val lines: List<TextLine>,
    val codes: List<ScannedCode>,
    val imageWidth: Int,
    val imageHeight: Int,
    val textTime: Duration,
    val codeTime: Duration,
)

interface TextReader {
    val name: String
    suspend fun read(image: RgbImage): List<TextLine>
    suspend fun close() {}
}

interface CodeReader {
    suspend fun read(image: RgbImage): List<ScannedCode>
    suspend fun close() {}
}

/** Reads text and barcodes at the same time. If one fails or the caller is cancelled, both stop. */
suspend fun scan(image: RgbImage, textReader: TextReader, codeReader: CodeReader): ScanResult = coroutineScope {
    val text = async { measureTimedValue { textReader.read(image) } }
    val codes = async { measureTimedValue { codeReader.read(image) } }
    val (lines, textTime) = text.await()
    val (found, codeTime) = codes.await()
    ScanResult(lines, found.map(ScannedCode::normalized), image.width, image.height, textTime, codeTime)
}

/** UPC-A is EAN-13 with a leading zero. Platforms disagree on which to report, so use UPC-A. */
internal fun ScannedCode.normalized(): ScannedCode =
    if (format == "EAN-13" && value.length == 13 && value.startsWith("0")) {
        copy(value = value.drop(1), format = "UPC-A")
    } else {
        this
    }
