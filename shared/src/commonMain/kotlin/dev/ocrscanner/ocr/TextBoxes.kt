package dev.ocrscanner.ocr

import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Turns the detector's probability map into rotated text boxes: group bright pixels, fit the
 * smallest rectangle around each group, then grow it, because the model predicts shrunken text.
 */
internal class TextBoxes(
    private val pixelThreshold: Float = 0.2f,
    private val boxThreshold: Float = 0.45f,
    private val growRatio: Float = 1.4f,
    private val maxBoxes: Int = 200,
) {
    fun find(map: FloatTensor, imageWidth: Int, imageHeight: Int): List<Quad> {
        val height = map.shape[2]
        val width = map.shape[3]
        val scaleX = imageWidth.toFloat() / width
        val scaleY = imageHeight.toFloat() / height
        val visited = BooleanArray(width * height)
        val stack = IntStack()
        val boxes = ArrayList<Quad>()

        for (start in 0 until width * height) {
            if (visited[start] || map.data[start] <= pixelThreshold) continue
            val group = collectGroup(map.data, width, height, start, visited, stack)
            if (group.count < MIN_PIXELS || group.score / group.count < boxThreshold) continue
            val rect = smallestRect(convexHull(group.edge)) ?: continue
            val grow = rect.width * rect.height * growRatio / (2 * (rect.width + rect.height))
            boxes += rect.grownBy(grow).toQuad(scaleX, scaleY)
            if (boxes.size == maxBoxes) break
        }
        return inReadingOrder(boxes)
    }

    private class Group(val edge: List<PointF>, val count: Int, val score: Float)

    private fun collectGroup(
        data: FloatArray, width: Int, height: Int, start: Int, visited: BooleanArray, stack: IntStack,
    ): Group {
        val edge = ArrayList<PointF>()
        var count = 0
        var score = 0f
        visited[start] = true
        stack.push(start)
        while (!stack.isEmpty) {
            val index = stack.pop()
            val x = index % width
            val y = index / width
            count++
            score += data[index]
            var isEdge = false
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until width || ny !in 0 until height) { isEdge = true; continue }
                val next = ny * width + nx
                if (data[next] <= pixelThreshold) { isEdge = true; continue }
                if (!visited[next]) { visited[next] = true; stack.push(next) }
            }
            if (isEdge) edge += PointF(x.toFloat(), y.toFloat())
        }
        return Group(edge, count, score)
    }

    private companion object {
        const val MIN_PIXELS = 12
    }
}

private class IntStack {
    private var items = IntArray(1024)
    private var size = 0
    val isEmpty get() = size == 0
    fun push(value: Int) {
        if (size == items.size) items = items.copyOf(size * 2)
        items[size++] = value
    }
    fun pop(): Int = items[--size]
}

/** A rectangle at any angle. (ux, uy) is the unit direction of its width. */
internal class RotatedRect(
    val centerX: Float, val centerY: Float, val width: Float, val height: Float, val ux: Float, val uy: Float,
) {
    fun grownBy(margin: Float) = RotatedRect(centerX, centerY, width + 2 * margin, height + 2 * margin, ux, uy)

    fun toQuad(scaleX: Float, scaleY: Float): Quad {
        // Point the width axis to the right, and the height axis down, so corners come out in reading order.
        val flat = abs(ux) >= abs(uy)
        var ax = if (flat) ux else -uy
        var ay = if (flat) uy else ux
        val w = if (flat) width else height
        val h = if (flat) height else width
        if (ax < 0) { ax = -ax; ay = -ay }
        val bx = -ay
        val by = ax
        fun corner(sx: Float, sy: Float) = PointF(
            (centerX + 0.5f + ax * w * sx + bx * h * sy) * scaleX,
            (centerY + 0.5f + ay * w * sx + by * h * sy) * scaleY,
        )
        return Quad(corner(-.5f, -.5f), corner(.5f, -.5f), corner(.5f, .5f), corner(-.5f, .5f))
    }
}

internal fun convexHull(points: List<PointF>): List<PointF> {
    val sorted = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
    if (sorted.size < 3) return sorted
    fun half(input: List<PointF>): MutableList<PointF> {
        val out = ArrayList<PointF>()
        for (p in input) {
            while (out.size >= 2 && cross(out[out.size - 2], out[out.size - 1], p) <= 0f) out.removeAt(out.lastIndex)
            out += p
        }
        out.removeAt(out.lastIndex)
        return out
    }
    return half(sorted) + half(sorted.asReversed())
}

private fun cross(a: PointF, b: PointF, c: PointF) = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

/** The smallest enclosing rectangle always shares a side with the hull, so try each side. */
internal fun smallestRect(hull: List<PointF>): RotatedRect? {
    if (hull.size < 3) return null
    var best: RotatedRect? = null
    var bestArea = Float.MAX_VALUE
    for (i in hull.indices) {
        val a = hull[i]
        val b = hull[(i + 1) % hull.size]
        val length = hypot(b.x - a.x, b.y - a.y)
        if (length == 0f) continue
        val ux = (b.x - a.x) / length
        val uy = (b.y - a.y) / length
        var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
        for (p in hull) {
            val u = p.x * ux + p.y * uy
            val v = -p.x * uy + p.y * ux
            minU = min(minU, u); maxU = max(maxU, u)
            minV = min(minV, v); maxV = max(maxV, v)
        }
        val area = (maxU - minU) * (maxV - minV)
        if (area < bestArea) {
            bestArea = area
            val u = (minU + maxU) / 2
            val v = (minV + maxV) / 2
            // +1 because a run of n pixels spans n, not n - 1.
            best = RotatedRect(u * ux - v * uy, u * uy + v * ux, maxU - minU + 1, maxV - minV + 1, ux, uy)
        }
    }
    return best
}

/** Top to bottom, then left to right among boxes that share a line. */
internal fun inReadingOrder(boxes: List<Quad>): List<Quad> {
    fun Quad.middle() = corners.sumOf { it.y.toDouble() } / 4
    fun Quad.lineHeight() = hypot((bottomLeft.x - topLeft.x).toDouble(), (bottomLeft.y - topLeft.y).toDouble())
    val lines = ArrayList<MutableList<Quad>>()
    for (box in boxes.sortedBy { it.middle() }) {
        val line = lines.lastOrNull()
        val first = line?.first()
        if (first != null && box.middle() - first.middle() < 0.5 * min(first.lineHeight(), box.lineHeight())) line += box
        else lines += mutableListOf(box)
    }
    return lines.flatMap { line -> line.sortedBy { it.topLeft.x } }
}
