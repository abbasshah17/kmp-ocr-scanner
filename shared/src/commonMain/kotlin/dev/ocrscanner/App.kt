package dev.ocrscanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ocrscanner.image.Quad
import dev.ocrscanner.resources.Res
import dev.ocrscanner.scan.ScanResult
import kotlin.math.min
import org.jetbrains.compose.resources.decodeToImageBitmap

@Composable
fun App(platform: ScannerPlatform) {
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            val model = viewModel { ScannerViewModel(platform) }
            ScannerScreen(platform, model)
        }
    }
}

@Composable
private fun ScannerScreen(platform: ScannerPlatform, model: ScannerViewModel) {
    val state = model.state.collectAsState()
    // Results change many times a second. Reading only these fields here keeps the camera
    // preview and the controls from recomposing each time.
    val source by remember { derivedStateOf { state.value.source } }
    val reader by remember { derivedStateOf { state.value.reader } }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(source == Source.Sample, { model.select(Source.Sample) }, { Text("Sample") })
            FilterChip(source == Source.Camera, { model.select(Source.Camera) }, { Text("Camera") })
            if (source == Source.Sample) Button(model::rescan) { Text("Scan again") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(reader == Reader.ShippedModel, { model.select(Reader.ShippedModel) }, { Text("PP-OCRv6") })
            FilterChip(reader == Reader.BuiltIn, { model.select(Reader.BuiltIn) }, { Text("Built-in OCR") })
        }
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
            when (source) {
                Source.Sample -> SampleImage(Modifier.fillMaxSize())
                Source.Camera -> platform.CameraPreview(Modifier.fillMaxSize(), model::onCameraFrame)
            }
            ResultBoxes(state, Modifier.fillMaxSize())
        }
        Results(state, Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun SampleImage(modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null) {
        value = Res.readBytes("files/sample_label.jpg").decodeToImageBitmap()
    }
    image?.let { Image(it, contentDescription = "Sample shipping label", modifier, contentScale = ContentScale.Fit) }
}

/** Reads the state while drawing, so a new result redraws this canvas without recomposing anything. */
@Composable
private fun ResultBoxes(state: State<ScannerState>, modifier: Modifier) {
    val path = remember { Path() }
    Canvas(modifier) {
        val result = state.value.result ?: return@Canvas
        val scale = min(size.width / result.imageWidth, size.height / result.imageHeight)
        val origin = Offset(
            (size.width - result.imageWidth * scale) / 2,
            (size.height - result.imageHeight * scale) / 2,
        )
        fun outline(box: Quad, color: Color) {
            path.rewind()
            box.corners.forEachIndexed { i, p ->
                val x = origin.x + p.x * scale
                val y = origin.y + p.y * scale
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, color, style = Stroke(2.dp.toPx()))
        }
        result.lines.forEach { outline(it.box, Color(0xFF4CAF50)) }
        result.codes.forEach { code -> code.box?.let { outline(it, Color(0xFFFFB300)) } }
    }
}

@Composable
private fun Results(state: State<ScannerState>, modifier: Modifier) {
    val current = state.value
    val result = current.result
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Text(
            when {
                current.error != null -> "Couldn't scan: ${current.error}"
                result != null -> timing(current.readerName, result)
                else -> "Scanning with ${current.readerName}…"
            },
            style = MaterialTheme.typography.labelLarge,
            color = if (current.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (result != null) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(result.codes) { Text("${it.format}: ${it.value}", color = MaterialTheme.colorScheme.primary) }
                items(result.lines) { Text(it.text) }
            }
        }
    }
}

private fun timing(reader: String, result: ScanResult) =
    "$reader: ${result.textTime.inWholeMilliseconds} ms · barcodes: ${result.codeTime.inWholeMilliseconds} ms"
