package dev.ocrscanner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.PaddleTextReader
import dev.ocrscanner.resources.Res
import dev.ocrscanner.scan.CodeScan
import dev.ocrscanner.scan.FrameGate
import dev.ocrscanner.scan.TextScan
import dev.ocrscanner.scan.scan
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Reader { ShippedModel, BuiltIn }

enum class Source { Sample, Camera }

/** One result: a line of text or a barcode, by its place in the list. */
data class Selection(val kind: Kind, val index: Int) {
    enum class Kind { Text, Code }
}

data class ScannerState(
    val reader: Reader = Reader.ShippedModel,
    val source: Source = Source.Sample,
    val readerName: String = "",
    /** The still picture on screen, or null while the camera is live. */
    val held: RgbImage? = null,
    val text: TextScan? = null,
    val codes: CodeScan? = null,
    val selected: Selection? = null,
    val textError: String? = null,
    val codeError: String? = null,
)

class ScannerViewModel(private val platform: ScannerPlatform) : ViewModel() {
    private val _state = MutableStateFlow(ScannerState())
    val state: StateFlow<ScannerState> = _state.asStateFlow()

    // Model runs are CPU-bound and share buffers, so they get one lane of their own.
    private val modelDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val shippedModel = PaddleTextReader(
        engine = platform.inferenceEngine,
        loadDictionary = { Res.readBytes("files/ppocrv6_small_dict.txt").decodeToString().split("\n") },
        dispatcher = modelDispatcher,
    )
    private val builtIn = platform.builtInTextReader()
    private val codeReader = platform.codeReader()

    private val textFrames = FrameGate()
    private val codeFrames = FrameGate()
    private val captureFrames = FrameGate()

    @Volatile
    private var cameraActive = false
    private var work: Job? = null
    private var capturing: Job? = null

    init {
        restart()
    }

    fun select(reader: Reader) {
        if (reader == _state.value.reader) return
        // Keeps the picture, so both readers can be compared on the same one.
        _state.update { it.copy(reader = reader, text = null, selected = null) }
        restart()
    }

    fun select(source: Source) {
        if (source == _state.value.source) return
        _state.update { it.copy(source = source) }
        clearPicture()
        restart()
    }

    fun rescan() {
        _state.update { it.copy(text = null, codes = null, selected = null) }
        restart()
    }

    /** Freezes the camera on its next frame, then reads that frame. */
    fun capture() {
        if (!cameraActive || capturing?.isActive == true) return
        capturing = viewModelScope.launch {
            val image = captureFrames.next()
            _state.update { it.copy(held = image, text = null, codes = null, selected = null) }
            restart()
        }
    }

    fun resumeCamera() {
        clearPicture()
        restart()
    }

    /**
     * Highlights a result, or clears the highlight if it was already on. While the camera is live, this
     * also freezes [image], the frame the result came from, so the highlight stays on the right spot.
     */
    fun select(item: Selection, image: RgbImage) {
        if (_state.value.held != null) {
            _state.update { it.copy(selected = item.takeIf { new -> new != it.selected }) }
            return
        }
        _state.update {
            it.copy(
                held = image,
                selected = item,
                text = it.text?.takeIf { scan -> scan.image === image },
                codes = it.codes?.takeIf { scan -> scan.image === image },
            )
        }
        restart()
    }

    /** Called on the camera thread. The frame is copied at most once, however many readers want it. */
    fun onCameraFrame(frame: () -> RgbImage) {
        if (!cameraActive) return
        val image = lazy(LazyThreadSafetyMode.NONE, frame)
        textFrames.offer(image::value)
        codeFrames.offer(image::value)
        captureFrames.offer(image::value)
    }

    private fun clearPicture() = _state.update { it.copy(held = null, text = null, codes = null, selected = null) }

    private fun restart() {
        capturing?.cancel()
        val previous = work
        val now = _state.value
        cameraActive = now.source == Source.Camera && now.held == null
        val name = if (now.reader == Reader.ShippedModel) shippedModel.name else builtIn.name
        _state.update { it.copy(readerName = name, textError = null, codeError = null) }
        work = viewModelScope.launch {
            previous?.cancelAndJoin()
            if (now.source == Source.Camera && now.held == null) scanLive() else scanStill(now)
        }
    }

    private suspend fun scanStill(now: ScannerState) {
        val image = now.held ?: platform.decodeImage(Res.readBytes("files/sample_label.jpg"))
        _state.update { it.copy(held = image) }
        coroutineScope {
            if (now.text?.image !== image) launch { readText(image) { true } }
            if (now.codes?.image !== image) launch { readCodes(image) { true } }
        }
    }

    /**
     * Text takes much longer to read than barcodes, so each has its own loop. Tied together, a barcode
     * would only be looked for once per text read, and a frame blurred by movement would lose it.
     */
    private suspend fun scanLive() = coroutineScope {
        launch { while (true) readText(textFrames.next()) { it.held == null } }
        launch {
            var lastFound = TimeSource.Monotonic.markNow()
            while (true) {
                readCodes(codeFrames.next()) { state ->
                    // One bad frame shouldn't make a barcode flicker off the screen.
                    val found = codes.isNotEmpty()
                    if (found) lastFound = TimeSource.Monotonic.markNow()
                    state.held == null && (found || lastFound.elapsedNow() > codeMemory)
                }
            }
        }
    }

    private suspend fun readText(image: RgbImage, accept: TextScan.(ScannerState) -> Boolean) {
        val reader = if (_state.value.reader == Reader.ShippedModel) shippedModel else builtIn
        try {
            val scan = reader.scan(image)
            _state.update { if (scan.accept(it)) it.copy(text = scan, textError = null) else it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(textError = e.message ?: "The text reader failed") }
        }
    }

    private suspend fun readCodes(image: RgbImage, accept: CodeScan.(ScannerState) -> Boolean) {
        try {
            val scan = codeReader.scan(image)
            _state.update { if (scan.accept(it)) it.copy(codes = scan, codeError = null) else it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(codeError = e.message ?: "The barcode reader failed") }
        }
    }

    override fun onCleared() {
        cameraActive = false
        // viewModelScope is already cancelled here, and native memory must still be freed.
        CoroutineScope(Dispatchers.Default).launch {
            shippedModel.close()
            builtIn.close()
            codeReader.close()
        }
    }

    private companion object {
        val codeMemory = 2.seconds
    }
}
