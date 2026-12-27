package dev.ocrscanner.image

import kotlin.math.hypot
import kotlin.math.min

/** Maps between an image and the view that shows it centred and scaled to fit. */
class ImageFit(image: RgbImage, viewWidth: Float, viewHeight: Float) {
    val scale = min(viewWidth / image.width, viewHeight / image.height)
    private val left = (viewWidth - image.width * scale) / 2
    private val top = (viewHeight - image.height * scale) / 2

    fun toView(point: PointF) = PointF(left + point.x * scale, top + point.y * scale)

    fun toImage(point: PointF) = PointF((point.x - left) / scale, (point.y - top) / scale)
}

/** The box a tap was meant for: the one it hit, or the nearest within [tolerance]. Small boxes win ties. */
fun List<Quad?>.indexOfNearest(point: PointF, tolerance: Float): Int? =
    withIndex()
        .mapNotNull { (index, quad) -> quad?.let { Triple(index, it.distanceTo(point), it.area()) } }
        .filter { (_, distance) -> distance <= tolerance }
        .minWithOrNull(compareBy({ it.second }, { it.third }))
        ?.first

/** 0 inside the box, otherwise the distance to its closest edge. */
internal fun Quad.distanceTo(point: PointF): Float {
    val edges = corners.indices.map { corners[it] to corners[(it + 1) % 4] }
    val sides = edges.map { (a, b) -> (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x) }
    if (sides.all { it >= 0 } || sides.all { it <= 0 }) return 0f
    return edges.minOf { (a, b) -> distanceToSegment(point, a, b) }
}

private fun distanceToSegment(p: PointF, a: PointF, b: PointF): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lengthSquared = dx * dx + dy * dy
    val t = if (lengthSquared == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
    return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
}

private fun Quad.area(): Float =
    hypot(topRight.x - topLeft.x, topRight.y - topLeft.y) * hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y)
