package dev.ocrscanner.ocr

import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.scan.TextLine
import dev.ocrscanner.scan.TextReader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * PP-OCRv6 small, run on the phone: find text boxes, then read each one.
 *
 * The buffers and sessions are reused, so only one read runs at a time. The mutex enforces that
 * even if callers overlap, and it makes [close] wait for a read that is still inside the model.
 */
class PaddleTextReader(
    private val engine: InferenceEngine,
    private val loadDictionary: suspend () -> List<String>,
    private val dispatcher: CoroutineDispatcher,
    private val minConfidence: Float = 0.5f,
) : TextReader {
    override val name = "PP-OCRv6 small"

    private class Loaded(val detector: ModelSession, val recognizer: ModelSession, val decoder: CtcDecoder)

    private val mutex = Mutex()
    private var loaded: Loaded? = null
    private var closed = false
    private val detectorInput = DetectorInput()
    private val recognizerInput = RecognizerInput()
    private val textBoxes = TextBoxes()

    override suspend fun read(image: RgbImage): List<TextLine> = withContext(dispatcher) {
        mutex.withLock {
            val models = load()
            val map = models.detector.run(detectorInput.prepare(image))
            val lines = ArrayList<TextLine>()
            for (box in textBoxes.find(map, image.width, image.height)) {
                // A native model call can't be interrupted, so cancellation takes effect between boxes.
                currentCoroutineContext().ensureActive()
                val decoded = models.decoder.decode(models.recognizer.run(recognizerInput.prepare(image, box)))
                if (decoded.text.isNotEmpty() && decoded.confidence >= minConfidence) {
                    lines += TextLine(decoded.text, decoded.confidence, box)
                }
            }
            lines
        }
    }

    private suspend fun load(): Loaded {
        check(!closed) { "This reader is closed" }
        loaded?.let { return it }
        val decoder = CtcDecoder(loadDictionary())
        val detector = engine.open(ModelFile.Detector)
        val recognizer = try {
            engine.open(ModelFile.Recognizer)
        } catch (e: Throwable) {
            detector.close()
            throw e
        }
        return Loaded(detector, recognizer, decoder).also { loaded = it }
    }

    override suspend fun close() = withContext(NonCancellable + dispatcher) {
        mutex.withLock {
            closed = true
            loaded?.run { detector.close(); recognizer.close() }
            loaded = null
        }
    }
}
