package dev.ocrscanner

import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.OnnxEngine
import dev.ocrscanner.ocr.PaddleTextReader
import dev.ocrscanner.scan.ScannedCode
import dev.ocrscanner.scan.TextLine
import dev.ocrscanner.scan.scan
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Runs the shipped PP-OCRv6 files on made-up shipping labels, using the same shared code as the phones. */
class RealModelTest {
    private val files = File("src/commonMain/composeResources/files")

    private class ScanResult(val lines: List<TextLine>, val codes: List<ScannedCode>)

    private fun scanLabel(name: String): ScanResult = runBlocking {
        val reader = PaddleTextReader(
            engine = OnnxEngine { File(files, it.fileName).path },
            loadDictionary = { File(files, "ppocrv6_small_dict.txt").readText().split("\n") },
            dispatcher = Dispatchers.Default,
        )
        val image = ImageIO.read(checkNotNull(javaClass.getResource("/$name")))
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        try {
            val frame = RgbImage(image.width, image.height, pixels)
            val text = reader.scan(frame)
            val codes = ZxingCodeReader().scan(frame)
            println("== $name: text ${text.time}, codes ${codes.time}")
            ScanResult(text.lines, codes.codes)
        } finally {
            reader.close()
        }.also { result ->
            result.lines.forEach { println("${(it.confidence * 100).toInt()}%  ${it.text}") }
            result.codes.forEach { println("[${it.format}] ${it.value}") }
        }
    }

    private fun ScanResult.assertReads(expected: List<String>) {
        val text = lines.joinToString("\n") { it.text }
        val missing = expected.filterNot { it in text }
        assertTrue(missing.isEmpty(), "Missing $missing in:\n$text")
    }

    private val fields = listOf("Jordan Example", "42 Sample Street", "Springfield", "TRK-7730-1845-92", "12.4 kg", "SKU: PX-20418-B")

    @Test
    fun readsAStraightLabelAndItsBarcode() {
        val result = scanLabel("label.png")
        result.assertReads(fields)
        assertEquals(listOf("TRK7730184592"), result.codes.map { it.value })
    }

    // ZXing also reports an EAN-8 that isn't on the tilted label, so this only checks the real code was found.
    @Test
    fun readsATiltedLabel() {
        val result = scanLabel("label-tilted.jpg")
        result.assertReads(fields)
        assertTrue("TRK7730184592" in result.codes.map { it.value })
    }

    @Test
    fun readsANoisyBlurredLabel() {
        val result = scanLabel("label-poor.jpg")
        result.assertReads(fields.take(4))
        assertEquals(listOf("TRK7730184592"), result.codes.map { it.value })
    }
}
