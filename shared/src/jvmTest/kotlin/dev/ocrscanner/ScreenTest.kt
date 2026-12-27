@file:OptIn(ExperimentalTestApi::class)

package dev.ocrscanner

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import dev.ocrscanner.image.RgbImage
import dev.ocrscanner.ocr.OnnxEngine
import dev.ocrscanner.scan.CodeReader
import dev.ocrscanner.scan.ScannedCode
import dev.ocrscanner.scan.TextLine
import dev.ocrscanner.scan.TextReader
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** The real screen and the real model, with ZXing for barcodes and a pretend camera. Pictures go to build/screens. */
class ScreenTest {
    @Test
    fun readsTheSampleAndLinksTextToPicture() = onAPhone {
        setContent { App(DesktopPlatform()) }
        waitForText("GROUND")
        waitForText("TRK7730184592")
        save("sample")
        onNodeWithText("TRK7730184592").performClick()
        waitForIdle()
        save("sample-selected")
    }

    @Test
    fun theListScrollsFromTheEmptySideOfARow() = onAPhone {
        setContent { App(DesktopPlatform()) }
        waitForText("TRK7730184592")
        waitForText("GROUND")
        repeat(4) {
            onRoot().performTouchInput {
                swipe(Offset(width - 8f, height - 10f), Offset(width - 8f, height - 400f))
            }
        }
        waitForIdle()
        onNodeWithText("Qty: 24").assertIsDisplayed()
    }

    @Test
    fun aBarcodeShowsWhileTextIsStillBeingRead() = onAPhone {
        setContent { App(DesktopPlatform(slowText = true)) }
        onNodeWithText("Built-in").performClick()
        onNodeWithText("Camera").performClick()
        waitForText("TRK7730184592")
        onNodeWithText("Slow reader: reading…").assertIsDisplayed()
    }

    @Test
    fun tappingALiveResultFreezesThePictureItCameFrom() = onAPhone {
        setContent { App(DesktopPlatform()) }
        onNodeWithText("Camera").performClick()
        waitForText("Freeze")
        waitForText("GROUND")
        save("camera")
        onNodeWithText("GROUND").performClick()
        waitForText("Back to live")
        waitForText("TRK7730184592")
        save("camera-frozen")
        val picture = onNodeWithContentDescription("Picture being read").getBoundsInRoot()
        assertEquals(360f, (picture.right - picture.left).value, 1f, "fills the width")
        onNodeWithText("Back to live").performClick()
        waitForText("Freeze")
    }

    private fun onAPhone(test: suspend ComposeUiTest.() -> Unit) =
        runSkikoComposeUiTest(size = Size(1080f, 2160f), density = Density(3f)) { test() }

    private fun ComposeUiTest.waitForText(text: String) =
        waitUntil("\"$text\" is on screen", 20_000) { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.save(name: String) {
        val file = File("build/screens/$name.png").apply { parentFile.mkdirs() }
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", file)
    }
}

private class DesktopPlatform(private val slowText: Boolean = false) : ScannerPlatform {
    override val inferenceEngine = OnnxEngine { File("src/commonMain/composeResources/files", it.fileName).path }

    override fun codeReader(): CodeReader = object : CodeReader {
        private val zxing = ZxingCodeReader()
        override suspend fun read(image: RgbImage): List<ScannedCode> = zxing.read(image)
    }

    override fun builtInTextReader() = object : TextReader {
        override val name = "Slow reader"
        override suspend fun read(image: RgbImage): List<TextLine> {
            if (slowText) delay(60_000)
            return emptyList()
        }
    }

    override suspend fun decodeImage(bytes: ByteArray): RgbImage = ImageIO.read(bytes.inputStream()).toRgbImage()

    override fun toImageBitmap(image: RgbImage): ImageBitmap =
        BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
            .apply { setRGB(0, 0, image.width, image.height, image.pixels, 0, image.width) }
            .toComposeImageBitmap()

    @Composable
    override fun CameraPreview(modifier: Modifier, onFrame: (() -> RgbImage) -> Unit) {
        val frame = remember { ImageIO.read(checkNotNull(javaClass.getResource("/label-poor.jpg"))).toRgbImage() }
        Image(remember { toImageBitmap(frame) }, "Camera", modifier)
        LaunchedEffect(Unit) {
            withContext(Dispatchers.Default) {
                while (isActive) {
                    onFrame { frame }
                    delay(33)
                }
            }
        }
    }

    private fun BufferedImage.toRgbImage() = RgbImage(width, height, getRGB(0, 0, width, height, null, 0, width))
}
