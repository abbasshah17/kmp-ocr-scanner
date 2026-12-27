package dev.ocrscanner.scan

import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import kotlin.time.Duration
import kotlin.time.measureTimedValue

data class TextLine(val text: String, val confidence: Float, val box: Quad)

data class ScannedCode(val value: String, val format: String, val box: Quad?)

/** What one frame held. The frame is kept because boxes only make sense on the picture they came from. */
class TextScan(val image: RgbImage, val lines: List<TextLine>, val time: Duration)

class CodeScan(val image: RgbImage, val codes: List<ScannedCode>, val time: Duration)

interface TextReader {
    val name: String
    suspend fun read(image: RgbImage): List<TextLine>
    suspend fun close() {}
}

interface CodeReader {
    suspend fun read(image: RgbImage): List<ScannedCode>
    suspend fun close() {}
}

suspend fun TextReader.scan(image: RgbImage): TextScan {
    val (lines, time) = measureTimedValue { read(image) }
    return TextScan(image, lines, time)
}

suspend fun CodeReader.scan(image: RgbImage): CodeScan {
    val (codes, time) = measureTimedValue { read(image) }
    return CodeScan(image, codes.map(ScannedCode::normalized), time)
}

/** UPC-A is EAN-13 with a leading zero. Platforms disagree on which to report, so use UPC-A. */
internal fun ScannedCode.normalized(): ScannedCode =
    if (format == "EAN-13" && value.length == 13 && value.startsWith("0")) {
        copy(value = value.drop(1), format = "UPC-A")
    } else {
        this
    }
