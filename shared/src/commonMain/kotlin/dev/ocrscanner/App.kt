package dev.ocrscanner

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ocrscanner.Selection.Kind
import dev.ocrscanner.image.ImageFit
import dev.ocrscanner.image.PointF
import dev.ocrscanner.image.Quad
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.image.indexOfNearest

private val textColor = Color(0xFF2E7D32)
private val codeColor = Color(0xFFE65100)
private val badgeStyle = TextStyle(Color.White, 11.sp, FontWeight.Bold)

private fun Kind.color() = if (this == Kind.Code) codeColor else textColor

/** The same label goes on the picture and in the list: 1, 2, 3 for text and B1, B2 for barcodes. */
private fun Selection.label() = if (kind == Kind.Code) "B${index + 1}" else "${index + 1}"

@Composable
fun App(platform: ScannerPlatform) {
    // Android and iOS pick light or dark status bar icons from the same setting.
    MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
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
    val held by remember { derivedStateOf { state.value.held } }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        // The camera is 4:3, so this fills the width on a phone and still leaves room for the results.
        val pictureHeight = min(maxWidth * 4 / 3, maxHeight * 0.68f)
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(source == Source.Sample, { model.select(Source.Sample) }, { Text("Sample") })
                FilterChip(source == Source.Camera, { model.select(Source.Camera) }, { Text("Camera") })
                FilterChip(reader == Reader.ShippedModel, { model.select(Reader.ShippedModel) }, { Text("PP-OCRv6") })
                FilterChip(reader == Reader.BuiltIn, { model.select(Reader.BuiltIn) }, { Text("Built-in") })
            }
            Box(Modifier.fillMaxWidth().height(pictureHeight).background(Color.Black)) {
                // The camera keeps running under a held frame, so going back to it is instant.
                if (source == Source.Camera) platform.CameraPreview(Modifier.fillMaxSize(), model::onCameraFrame)
                held?.let { HeldPicture(platform, it) }
                ResultBoxes(state, model::select, Modifier.fillMaxSize())
                Button(
                    onClick = {
                        when {
                            source == Source.Sample -> model.rescan()
                            held == null -> model.capture()
                            else -> model.resumeCamera()
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                ) {
                    Text(if (source == Source.Sample) "Scan again" else if (held == null) "Freeze" else "Back to live")
                }
            }
            Results(state, model::select, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun HeldPicture(platform: ScannerPlatform, image: RgbImage) {
    val bitmap = remember(image) { platform.toImageBitmap(image) }
    Image(bitmap, "Picture being read", Modifier.fillMaxSize().background(Color.Black), contentScale = ContentScale.Fit)
}

/** Reads the state while drawing, so a new result redraws this canvas without recomposing anything. */
@Composable
private fun ResultBoxes(state: State<ScannerState>, onSelect: (Selection, RgbImage) -> Unit, modifier: Modifier) {
    val path = remember { Path() }
    val measurer = rememberTextMeasurer(cacheSize = 128)
    val tapModifier = Modifier.pointerInput(onSelect) {
        detectTapGestures { tap ->
            state.value.resultAt(tap, size.width, size.height, tolerance = 16.dp.toPx())
                ?.let { (item, image) -> onSelect(item, image) }
        }
    }
    Canvas(modifier.then(tapModifier)) {
        val current = state.value
        fun draw(kind: Kind, image: RgbImage, boxes: List<Quad?>) {
            val fit = ImageFit(image, size.width, size.height)
            boxes.forEachIndexed { i, box ->
                val item = Selection(kind, i)
                // With one result picked out, the others step back so it can't be missed in a busy picture.
                if (box != null) drawBox(box, item, fit, path, measurer, current.selected?.let { it == item })
            }
        }
        current.text?.run { draw(Kind.Text, image, lines.map { it.box }) }
        current.codes?.run { draw(Kind.Code, image, codes.map { it.box }) }
    }
}

private fun ScannerState.resultAt(tap: Offset, width: Int, height: Int, tolerance: Float): Pair<Selection, RgbImage>? {
    fun find(kind: Kind, image: RgbImage, boxes: List<Quad?>): Pair<Selection, RgbImage>? {
        val fit = ImageFit(image, width.toFloat(), height.toFloat())
        val point = fit.toImage(PointF(tap.x, tap.y))
        return boxes.indexOfNearest(point, tolerance / fit.scale)?.let { Selection(kind, it) to image }
    }
    return codes?.run { find(Kind.Code, image, codes.map { it.box }) }
        ?: text?.run { find(Kind.Text, image, lines.map { it.box }) }
}

/** [selected] is null when nothing is selected. */
private fun DrawScope.drawBox(
    box: Quad, item: Selection, fit: ImageFit, path: Path, measurer: TextMeasurer, selected: Boolean?,
) {
    val color = item.kind.color()
    val alpha = if (selected == false) 0.3f else 1f
    val corners = box.corners.map(fit::toView)
    path.rewind()
    corners.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
    path.close()
    if (selected == true) drawPath(path, color, alpha = 0.3f)
    drawPath(path, color, alpha, Stroke((if (selected == true) 4 else 2).dp.toPx()))

    if (selected == false) return
    val label = measurer.measure(item.label(), badgeStyle)
    val badge = Size(label.size.width + 8.dp.toPx(), label.size.height.toFloat())
    // Sits to the left of the box, where it doesn't cover the text, unless that is off the picture.
    val corner = corners.first()
    val topLeft = Offset(
        (corner.x - badge.width).coerceIn(0f, size.width - badge.width),
        corner.y.coerceIn(0f, size.height - badge.height),
    )
    drawRoundRect(color, topLeft, badge, CornerRadius(4.dp.toPx()))
    drawText(label, topLeft = topLeft + Offset(4.dp.toPx(), 0f))
}

@Composable
private fun Results(state: State<ScannerState>, onSelect: (Selection, RgbImage) -> Unit, modifier: Modifier) {
    val current = state.value
    val codes = current.codes
    val text = current.text
    val list = rememberLazyListState()
    LaunchedEffect(current.selected) {
        val selected = current.selected ?: return@LaunchedEffect
        val index = if (selected.kind == Kind.Code) selected.index else (codes?.codes?.size ?: 0) + selected.index
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.animateScrollToItem(index)
    }
    Column(modifier) {
        Status(current, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = 16.dp)) {
            if (codes != null) {
                itemsIndexed(codes.codes) { i, code ->
                    val item = Selection(Kind.Code, i)
                    ResultRow(item, code.value, code.format, item == current.selected) { onSelect(item, codes.image) }
                }
            }
            if (text != null) {
                itemsIndexed(text.lines) { i, line ->
                    val item = Selection(Kind.Text, i)
                    ResultRow(item, line.text, "", item == current.selected) { onSelect(item, text.image) }
                }
            }
        }
    }
}

@Composable
private fun Status(state: ScannerState, modifier: Modifier) {
    val text = when {
        state.textError != null -> "Text failed: ${state.textError}"
        state.text != null -> "${state.readerName}: ${state.text.lines.size} lines, ${state.text.time.inWholeMilliseconds} ms"
        else -> "${state.readerName}: reading…"
    }
    val codes = when {
        state.codeError != null -> "Barcodes failed: ${state.codeError}"
        state.codes == null -> "Barcodes: looking…"
        state.codes.codes.isEmpty() -> "Barcodes: none in view"
        else -> "Barcodes: ${state.codes.codes.size}, ${state.codes.time.inWholeMilliseconds} ms"
    }
    val normal = MaterialTheme.colorScheme.onSurfaceVariant
    val error = MaterialTheme.colorScheme.error
    Column(modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = if (state.textError != null) error else normal)
        Text(codes, style = MaterialTheme.typography.labelMedium, color = if (state.codeError != null) error else normal)
    }
}

/** Fills the width, so the list can be dragged and tapped anywhere and not only on the words. */
@Composable
private fun ResultRow(item: Selection, value: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) item.kind.color().copy(alpha = 0.2f) else Color.Transparent
    Row(
        Modifier.fillMaxWidth().background(background).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Text(
            item.label(),
            Modifier.widthIn(min = 28.dp).background(item.kind.color(), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
            style = badgeStyle,
            textAlign = TextAlign.Center,
        )
        Text(value, Modifier.weight(1f))
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.labelMedium)
    }
}
