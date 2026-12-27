package dev.ocrscanner.ocr

import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Straightens one text box into the 48-pixel-high strip the recognizer expects. */
internal class RecognizerInput(private val maxWidth: Int = 1600) {
    private var buffer = FloatArray(0)

    fun prepare(image: RgbImage, box: Quad): FloatTensor {
        // A tall, narrow box is text on its side: read it from the bottom up.
        val quad = if (distance(box.topLeft, box.bottomLeft) >= 1.5f * distance(box.topLeft, box.topRight)) {
            Quad(box.topRight, box.bottomRight, box.bottomLeft, box.topLeft)
        } else {
            box
        }
        val boxWidth = max(1f, distance(quad.topLeft, quad.topRight))
        val boxHeight = max(1f, distance(quad.topLeft, quad.bottomLeft))
        val width = min(maxWidth, max(16, ceil(HEIGHT * boxWidth / boxHeight).toInt()))
        val plane = width * HEIGHT
        if (buffer.size < plane * 3) buffer = FloatArray(plane * 3)

        val sampler = BilinearSampler(image)
        var i = 0
        for (y in 0 until HEIGHT) {
            val v = (y + 0.5f) / HEIGHT
            val leftX = quad.topLeft.x + (quad.bottomLeft.x - quad.topLeft.x) * v
            val leftY = quad.topLeft.y + (quad.bottomLeft.y - quad.topLeft.y) * v
            val rightX = quad.topRight.x + (quad.bottomRight.x - quad.topRight.x) * v
            val rightY = quad.topRight.y + (quad.bottomRight.y - quad.topRight.y) * v
            for (x in 0 until width) {
                val u = (x + 0.5f) / width
                sampler.sample(leftX + (rightX - leftX) * u - 0.5f, leftY + (rightY - leftY) * u - 0.5f)
                buffer[i] = sampler.blue / 127.5f - 1f
                buffer[plane + i] = sampler.green / 127.5f - 1f
                buffer[2 * plane + i] = sampler.red / 127.5f - 1f
                i++
            }
        }
        return FloatTensor(buffer, intArrayOf(1, 3, HEIGHT, width))
    }

    private fun distance(a: PointF, b: PointF) = hypot(a.x - b.x, a.y - b.y)

    private companion object {
        const val HEIGHT = 48
    }
}
