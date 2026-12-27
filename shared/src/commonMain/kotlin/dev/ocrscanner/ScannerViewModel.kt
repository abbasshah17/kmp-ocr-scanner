package dev.ocrscanner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.PaddleTextReader
import dev.ocrscanner.resources.Res
import dev.ocrscanner.scan.FrameGate
import dev.ocrscanner.scan.ScanResult
import dev.ocrscanner.scan.TextReader
import dev.ocrscanner.scan.scan
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Reader { ShippedModel, BuiltIn }

enum class Source { Sample, Camera }

data class ScannerState(
    val reader: Reader = Reader.ShippedModel,
    val source: Source = Source.Sample,
    val readerName: String = "",
    val result: ScanResult? = null,
    val error: String? = null,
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

    private val gate = FrameGate()

    @Volatile
    private var cameraActive = false
    private var work: Job? = null

    init {
        restart()
    }

    fun select(reader: Reader) {
        if (reader == _state.value.reader) return
        _state.update { it.copy(reader = reader) }
        restart()
    }

    fun select(source: Source) {
        if (source == _state.value.source) return
        _state.update { it.copy(source = source) }
        restart()
    }

    fun rescan() = restart()

    /** Called on the camera thread. */
    fun onCameraFrame(frame: RgbImage) {
        if (cameraActive) gate.offer(frame)
    }

    private fun restart() {
        val previous = work
        val (reader, source) = _state.value.run { reader to source }
        cameraActive = source == Source.Camera
        val textReader = if (reader == Reader.ShippedModel) shippedModel else builtIn
        _state.update { it.copy(readerName = textReader.name, result = null, error = null) }
        work = viewModelScope.launch {
            previous?.cancelAndJoin()
            when (source) {
                Source.Sample -> scanInto(textReader) {
                    platform.decodeImage(Res.readBytes("files/sample_label.jpg"))
                }
                Source.Camera -> gate.latest.collect { frame -> scanInto(textReader) { frame } }
            }
        }
    }

    private suspend fun scanInto(textReader: TextReader, image: suspend () -> RgbImage) {
        try {
            val result = scan(image(), textReader, codeReader)
            _state.update { it.copy(result = result, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "The scan failed") }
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
}
