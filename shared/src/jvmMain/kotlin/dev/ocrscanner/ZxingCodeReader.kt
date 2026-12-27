package dev.ocrscanner

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.scan.CodeReader
import dev.ocrscanner.scan.ScannedCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Barcode reader for desktop tests. Phones use ML Kit and Vision instead. */
class ZxingCodeReader : CodeReader {
    override suspend fun read(image: RgbImage): List<ScannedCode> = withContext(Dispatchers.Default) {
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, image.pixels)))
        val results = try {
            GenericMultipleBarcodeReader(MultiFormatReader())
                .decodeMultiple(bitmap, mapOf(DecodeHintType.TRY_HARDER to true))
        } catch (_: NotFoundException) {
            emptyArray()
        }
        results.map { ScannedCode(it.text, it.barcodeFormat.name.replace('_', '-'), box = null) }
    }
}
