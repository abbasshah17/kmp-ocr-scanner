package dev.ocrscanner.ocr

import dev.ocrscanner.image.RgbImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Resizes and normalises an image for the text detector. Keeps its buffer between calls. */
internal class DetectorInput(private val maxSide: Int = 960) {
    private var buffer = FloatArray(0)

    fun prepare(image: RgbImage): FloatTensor {
        val scale = min(1f, maxSide.toFloat() / max(image.width, image.height))
        val width = toMultipleOf32(image.width * scale)
        val height = toMultipleOf32(image.height * scale)
        val plane = width * height
        if (buffer.size != plane * 3) buffer = FloatArray(plane * 3)

        val sampler = BilinearSampler(image)
        val scaleX = image.width.toFloat() / width
        val scaleY = image.height.toFloat() / height
        var i = 0
        for (y in 0 until height) {
            val sourceY = (y + 0.5f) * scaleY - 0.5f
            for (x in 0 until width) {
                sampler.sample((x + 0.5f) * scaleX - 0.5f, sourceY)
                // The model was trained on BGR input with these per-channel constants, in this order.
                buffer[i] = (sampler.blue / 255f - 0.485f) / 0.229f
                buffer[plane + i] = (sampler.green / 255f - 0.456f) / 0.224f
                buffer[2 * plane + i] = (sampler.red / 255f - 0.406f) / 0.225f
                i++
            }
        }
        return FloatTensor(buffer, intArrayOf(1, 3, height, width))
    }

    private fun toMultipleOf32(side: Float): Int = max(32, (side / 32f).roundToInt() * 32)
}

/** Bilinear lookup that writes to fields, so sampling a pixel allocates nothing. */
internal class BilinearSampler(private val image: RgbImage) {
    var red = 0f; private set
    var green = 0f; private set
    var blue = 0f; private set

    fun sample(x: Float, y: Float) {
        val cx = x.coerceIn(0f, (image.width - 1).toFloat())
        val cy = y.coerceIn(0f, (image.height - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(x0 + 1, image.width - 1)
        val y1 = min(y0 + 1, image.height - 1)
        val fx = cx - x0
        val fy = cy - y0
        val p00 = image.pixels[y0 * image.width + x0]
        val p10 = image.pixels[y0 * image.width + x1]
        val p01 = image.pixels[y1 * image.width + x0]
        val p11 = image.pixels[y1 * image.width + x1]
        val w00 = (1 - fx) * (1 - fy)
        val w10 = fx * (1 - fy)
        val w01 = (1 - fx) * fy
        val w11 = fx * fy
        red = (p00 shr 16 and 255) * w00 + (p10 shr 16 and 255) * w10 + (p01 shr 16 and 255) * w01 + (p11 shr 16 and 255) * w11
        green = (p00 shr 8 and 255) * w00 + (p10 shr 8 and 255) * w10 + (p01 shr 8 and 255) * w01 + (p11 shr 8 and 255) * w11
        blue = (p00 and 255) * w00 + (p10 and 255) * w10 + (p01 and 255) * w01 + (p11 and 255) * w11
    }
}
