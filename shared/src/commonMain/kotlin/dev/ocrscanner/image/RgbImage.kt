package dev.ocrscanner.image

/** An upright image as packed ARGB pixels, the one format every platform can produce cheaply. */
class RgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "Empty image: ${width}x$height" }
        require(pixels.size >= width * height) { "Pixel buffer is too small" }
    }
}

data class PointF(val x: Float, val y: Float)

/** Four corners in reading order: top-left, top-right, bottom-right, bottom-left. */
data class Quad(val topLeft: PointF, val topRight: PointF, val bottomRight: PointF, val bottomLeft: PointF) {
    val corners: List<PointF> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    companion object {
        fun ofRect(left: Float, top: Float, right: Float, bottom: Float) =
            Quad(PointF(left, top), PointF(right, top), PointF(right, bottom), PointF(left, bottom))
    }
}
