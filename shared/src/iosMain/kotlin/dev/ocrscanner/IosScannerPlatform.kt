@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.ocrscanner

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.InferenceEngine
import dev.ocrscanner.scan.CodeReader
import dev.ocrscanner.scan.ScannedCode
import dev.ocrscanner.scan.TextLine
import dev.ocrscanner.scan.TextReader
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Foundation.create
import platform.UIKit.UIGraphicsPopContext
import platform.UIKit.UIGraphicsPushContext
import platform.UIKit.UIImage
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextTranslateCTM
import platform.ImageIO.CGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyOrientationRight
import platform.ImageIO.kCGImagePropertyOrientationUp
import platform.Vision.VNBarcodeObservation
import platform.Vision.VNDetectBarcodesRequest
import platform.Vision.VNDetectBarcodesRequestRevision2
import platform.Vision.VNImageRequestHandler
import platform.Vision.VNRecognizeTextRequest
import platform.Vision.VNRecognizedText
import platform.Vision.VNRecognizedTextObservation
import platform.Vision.VNRectangleObservation
import platform.Vision.VNRequest
import platform.Vision.VNRequestTextRecognitionLevelAccurate
import platform.posix.memcpy

class IosScannerPlatform(runtime: OnnxRuntimeBridge) : ScannerPlatform {
    override val inferenceEngine: InferenceEngine = IosInferenceEngine(runtime)

    override fun codeReader(): CodeReader = VisionCodeReader()

    override fun builtInTextReader(): TextReader = VisionTextReader()

    override suspend fun decodeImage(bytes: ByteArray): RgbImage = withContext(Dispatchers.Default) {
        autoreleasepool {
            val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
            checkNotNull(UIImage.imageWithData(data)) { "Unreadable image" }.toRgbImage()
        }
    }

    override fun toImageBitmap(image: RgbImage): ImageBitmap {
        val rowBytes = image.width * 4
        val bytes = ByteArray(rowBytes * image.height)
        image.pixels.usePinned { from ->
            bytes.usePinned { to -> memcpy(to.addressOf(0), from.addressOf(0), bytes.size.toULong()) }
        }
        val info = ImageInfo(image.width, image.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        return Image.makeRaster(info, bytes, rowBytes).toComposeImageBitmap()
    }

    @Composable
    override fun CameraPreview(modifier: Modifier, onFrame: (() -> RgbImage) -> Unit) = AvCameraPreview(modifier, onFrame)
}

/** One 32-bit little-endian pixel is B, G, R, A in memory, which is what a Kotlin ARGB Int looks like. */
internal val bgraBitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little

private fun UIImage.toRgbImage(): RgbImage {
    val width = size.useContents { (width * scale).toInt() }
    val height = size.useContents { (height * scale).toInt() }
    val pixels = IntArray(width * height)
    pixels.usePinned { pinned ->
        val space = CGColorSpaceCreateDeviceRGB()
        val context = CGBitmapContextCreate(
            pinned.addressOf(0), width.toULong(), height.toULong(), 8u, (width * 4).toULong(), space, bgraBitmapInfo,
        )
        CGColorSpaceRelease(space)
        checkNotNull(context) { "Couldn't draw the image" }
        // UIKit draws from the top left and applies the photo's rotation. CoreGraphics starts at the bottom.
        CGContextTranslateCTM(context, 0.0, height.toDouble())
        CGContextScaleCTM(context, 1.0, -1.0)
        UIGraphicsPushContext(context)
        drawInRect(CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
        UIGraphicsPopContext()
        CGContextRelease(context)
    }
    return RgbImage(width, height, pixels)
}

/** Core Graphics objects aren't managed by Kotlin's garbage collector, so release them by hand. */
private inline fun <T> RgbImage.withCGImage(block: (CGImageRef) -> T): T = pixels.usePinned { pinned ->
    val space = CGColorSpaceCreateDeviceRGB()
    val context = CGBitmapContextCreate(
        pinned.addressOf(0), width.toULong(), height.toULong(), 8u, (width * 4).toULong(), space, bgraBitmapInfo,
    )
    CGColorSpaceRelease(space)
    checkNotNull(context) { "Couldn't wrap the image" }
    val image = CGBitmapContextCreateImage(context)
    CGContextRelease(context)
    checkNotNull(image) { "Couldn't wrap the image" }
    try {
        block(image)
    } finally {
        CGImageRelease(image)
    }
}

/** Runs one Vision request. Vision blocks its thread, so this belongs on the IO dispatcher. */
private suspend fun RgbImage.perform(
    request: VNRequest, orientation: CGImagePropertyOrientation = kCGImagePropertyOrientationUp,
): List<*> = withContext(Dispatchers.IO) {
    autoreleasepool {
        withCGImage { image ->
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                val handler = VNImageRequestHandler(cGImage = image, orientation = orientation, options = emptyMap<Any?, Any>())
                check(handler.performRequests(listOf(request), error.ptr)) {
                    error.value?.localizedDescription ?: "Vision failed"
                }
            }
        }
        request.results.orEmpty()
    }
}

/** Vision uses 0 to 1 with the origin at the bottom left. */
private fun VNRectangleObservation.toQuad(image: RgbImage): Quad {
    fun CValue<CGPoint>.toPixels() =
        useContents { PointF((x * image.width).toFloat(), ((1 - y) * image.height).toFloat()) }
    return Quad(topLeft.toPixels(), topRight.toPixels(), bottomRight.toPixels(), bottomLeft.toPixels())
}

/**
 * The same corners, when Vision was told the picture is lying on its side and turned it clockwise. Vision names
 * corners by the way the barcode reads, so the names stay right.
 */
private fun Quad.turnedBack(image: RgbImage): Quad {
    val sideways = image.width.toFloat() / image.height
    fun PointF.back() = PointF(y * sideways, image.height - x / sideways)
    return Quad(topLeft.back(), topRight.back(), bottomRight.back(), bottomLeft.back())
}

private class VisionTextReader : TextReader {
    override val name = "Apple Vision"

    override suspend fun read(image: RgbImage): List<TextLine> {
        val request = VNRecognizeTextRequest().apply {
            recognitionLevel = VNRequestTextRecognitionLevelAccurate
            recognitionLanguages = listOf("en-US")
            // Correction "fixes" tracking numbers and SKUs into words.
            usesLanguageCorrection = false
        }
        return image.perform(request).filterIsInstance<VNRecognizedTextObservation>().mapNotNull { found ->
            (found.topCandidates(1u).firstOrNull() as? VNRecognizedText)
                ?.let { TextLine(it.string, it.confidence, found.toQuad(image)) }
        }
    }
}

private val isSimulator = NSProcessInfo.processInfo.environment.containsKey("SIMULATOR_UDID")

private class VisionCodeReader : CodeReader {
    /** On a slightly blurred picture, Vision can miss a barcode one way up and read it on its side. */
    override suspend fun read(image: RgbImage): List<ScannedCode> =
        find(image, kCGImagePropertyOrientationUp) { it }
            .ifEmpty { find(image, kCGImagePropertyOrientationRight) { it.turnedBack(image) } }

    private suspend fun find(
        image: RgbImage, orientation: CGImagePropertyOrientation, place: (Quad) -> Quad,
    ): List<ScannedCode> =
        image.perform(newRequest(), orientation).filterIsInstance<VNBarcodeObservation>().mapNotNull { found ->
            found.payloadStringValue?.let { ScannedCode(it, formatName(found.symbology), place(found.toQuad(image))) }
        }

    /**
     * The iOS 26 simulator can't run Vision's barcode models on its GPU: it fails with "Could not create
     * inference context", or finds nothing. Revision 2 on the CPU works.
     * It only reports a flat line across the bars, though. Phones use Vision's default, which gives all four corners.
     */
    private fun newRequest() = VNDetectBarcodesRequest().apply {
        if (isSimulator) {
            revision = VNDetectBarcodesRequestRevision2
            usesCPUOnly = true
        }
    }

    private fun formatName(symbology: String?): String = when (val name = symbology?.removePrefix("VNBarcodeSymbology")) {
        null -> "Barcode"
        "EAN13" -> "EAN-13"
        "EAN8" -> "EAN-8"
        "UPCE" -> "UPC-E"
        "DataMatrix" -> "Data Matrix"
        else -> if (name.startsWith("Code") && name.length > 4 && name[4].isDigit()) "Code " + name.drop(4) else name
    }
}
