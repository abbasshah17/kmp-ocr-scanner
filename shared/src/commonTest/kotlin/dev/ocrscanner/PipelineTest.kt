@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.ocrscanner

import dev.ocrscanner.image.ImageFit
import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.image.indexOfNearest
import dev.ocrscanner.ocr.CtcDecoder
import dev.ocrscanner.ocr.FloatTensor
import dev.ocrscanner.ocr.InferenceEngine
import dev.ocrscanner.ocr.ModelFile
import dev.ocrscanner.ocr.ModelSession
import dev.ocrscanner.ocr.PaddleTextReader
import dev.ocrscanner.ocr.TextBoxes
import dev.ocrscanner.ocr.convexHull
import dev.ocrscanner.ocr.inReadingOrder
import dev.ocrscanner.ocr.smallestRect
import dev.ocrscanner.scan.FrameGate
import dev.ocrscanner.scan.ScannedCode
import dev.ocrscanner.scan.normalized
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class PipelineTest {
    @Test
    fun ctcDropsRepeatsAndBlanksButKeepsDoubleLetters() {
        val decoder = CtcDecoder(listOf("A", "B", "漢"))
        // classes: 0 blank, 1 A, 2 B, 3 漢, 4 space
        val best = intArrayOf(1, 1, 0, 1, 4, 2, 2)
        val data = FloatArray(best.size * 5)
        best.forEachIndexed { step, c -> data[step * 5 + c] = 0.9f }
        val decoded = decoder.decode(FloatTensor(data, intArrayOf(1, best.size, 5)))
        assertEquals("AA B", decoded.text)
        assertEquals(0.9f, decoded.confidence, 0.001f)
    }

    @Test
    fun ctcIgnoresCharactersOutsideAscii() {
        val decoder = CtcDecoder(listOf("A", "漢"))
        val decoded = decoder.decode(FloatTensor(floatArrayOf(0f, 0.4f, 0.6f, 0f), intArrayOf(1, 1, 4)))
        assertEquals("A", decoded.text)
    }

    @Test
    fun smallestRectFollowsATiltedShape() {
        val tilted = listOf(PointF(0f, 0f), PointF(30f, 30f), PointF(25f, 35f), PointF(-5f, 5f))
        val rect = smallestRect(convexHull(tilted))!!
        assertEquals(42.4f + 1, max(rect.width, rect.height), 0.1f)
        assertEquals(7.07f + 1, min(rect.width, rect.height), 0.1f)
        assertEquals(abs(rect.ux), abs(rect.uy), 0.001f)
    }

    @Test
    fun findsOneBoxPerBlobAndScalesItToTheImage() {
        val map = FloatArray(64 * 64)
        for (y in 10 until 16) for (x in 8 until 40) map[y * 64 + x] = 0.9f
        for (y in 40 until 46) for (x in 20 until 60) map[y * 64 + x] = 0.9f
        val boxes = TextBoxes().find(FloatTensor(map, intArrayOf(1, 1, 64, 64)), 128, 128)
        assertEquals(2, boxes.size)
        val first = boxes[0]
        assertTrue(first.topLeft.x < 16f && first.topRight.x > 78f, "box should surround the text: $first")
        assertTrue(first.topLeft.y < 20f && first.bottomLeft.y > 30f, "box should surround the text: $first")
    }

    @Test
    fun ordersBoxesByLineThenLeftToRight() {
        val right = Quad.ofRect(100f, 12f, 150f, 32f)
        val left = Quad.ofRect(0f, 15f, 50f, 35f)
        val below = Quad.ofRect(0f, 60f, 50f, 80f)
        assertEquals(listOf(left, right, below), inReadingOrder(listOf(below, right, left)))
    }

    @Test
    fun reportsUpcATheSameWayOnBothPlatforms() {
        assertEquals("UPC-A", ScannedCode("0036000291452", "EAN-13", null).normalized().format)
        assertEquals("036000291452", ScannedCode("0036000291452", "EAN-13", null).normalized().value)
        assertEquals("EAN-13", ScannedCode("4006381333931", "EAN-13", null).normalized().format)
    }

    @Test
    fun frameGateOnlyTakesAFrameWhenAReaderIsWaiting() = runTest {
        val gate = FrameGate()
        var copied = 0
        val offer = { gate.offer { copied++; blank() } }
        offer()
        assertEquals(0, copied, "nobody is waiting yet")
        val frame = async { gate.next() }
        runCurrent()
        offer()
        offer()
        frame.await()
        assertEquals(1, copied)
    }

    @Test
    fun frameGateSkipsAFrameLeftByACancelledWait() = runTest {
        val gate = FrameGate()
        val abandoned = launch { gate.next() }
        runCurrent()
        gate.offer { blank() }
        abandoned.cancel()
        runCurrent()
        val fresh = blank()
        val frame = async { gate.next() }
        runCurrent()
        gate.offer { fresh }
        assertSame(fresh, frame.await())
    }

    @Test
    fun aTapFindsTheBoxUnderItOrJustBesideIt() {
        val fit = ImageFit(RgbImage(100, 100, IntArray(10_000)), 400f, 200f) // Twice the size, 100 empty on each side.
        assertEquals(PointF(100f, 0f), fit.toView(PointF(0f, 0f)))
        assertEquals(PointF(50f, 50f), fit.toImage(PointF(200f, 100f)))

        val boxes = listOf(Quad.ofRect(0f, 0f, 90f, 90f), null, Quad.ofRect(40f, 40f, 60f, 60f))
        assertEquals(2, boxes.indexOfNearest(PointF(50f, 50f), 5f), "the smaller of two nested boxes")
        assertEquals(0, boxes.indexOfNearest(PointF(93f, 50f), 5f), "slightly outside")
        assertEquals(null, boxes.indexOfNearest(PointF(99f, 50f), 5f))
    }

    @Test
    fun closesTheDetectorWhenTheRecognizerFailsToLoad() = runTest {
        val engine = FakeEngine(failOn = ModelFile.Recognizer)
        val reader = PaddleTextReader(engine, { listOf("A") }, StandardTestDispatcher(testScheduler))
        assertFailsWith<IllegalStateException> { reader.read(blank()) }
        assertEquals(1, engine.closed)
    }

    @Test
    fun closeReleasesBothModelsAndBlocksLaterReads() = runTest {
        val engine = FakeEngine()
        val reader = PaddleTextReader(engine, { listOf("A") }, StandardTestDispatcher(testScheduler))
        reader.read(blank())
        reader.read(blank())
        assertEquals(2, engine.opened, "models should load once")
        reader.close()
        assertEquals(2, engine.closed)
        assertFailsWith<IllegalStateException> { reader.read(blank()) }
    }

    private fun blank() = RgbImage(64, 64, IntArray(64 * 64))

    private class FakeEngine(private val failOn: ModelFile? = null) : InferenceEngine {
        var opened = 0
        var closed = 0
        override suspend fun open(model: ModelFile): ModelSession {
            check(model != failOn) { "corrupt model" }
            opened++
            return object : ModelSession {
                override fun run(input: FloatTensor) =
                    FloatTensor(FloatArray(input.shape[2] * input.shape[3]), intArrayOf(1, 1, input.shape[2], input.shape[3]))
                override fun close() { closed++ }
            }
        }
    }
}
