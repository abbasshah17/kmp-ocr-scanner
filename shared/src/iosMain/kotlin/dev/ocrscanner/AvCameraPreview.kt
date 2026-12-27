@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.ocrscanner

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitView
import dev.ocrscanner.image.RgbImage
import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceFormat
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureVideoOrientationPortrait
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualWideCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInTripleCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInUltraWideCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureExposureModeContinuousAutoExposure
import platform.AVFoundation.AVCaptureFocusModeContinuousAutoFocus
import platform.AVFoundation.constituentDevices
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.deviceType
import platform.AVFoundation.exposureMode
import platform.AVFoundation.focusMode
import platform.AVFoundation.isExposureModeSupported
import platform.AVFoundation.isFocusModeSupported
import platform.AVFoundation.requestAccessForMediaType
import platform.AVFoundation.videoZoomFactor
import platform.AVFoundation.virtualDeviceSwitchOverVideoZoomFactors
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMVideoFormatDescriptionGetDimensions
import platform.CoreVideo.CVImageBufferRef
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelBufferPixelFormatTypeKey
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSNumber
import platform.CoreFoundation.CFRetain
import platform.QuartzCore.CATransaction
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.posix.memcpy

private enum class CameraAccess { Asking, Allowed, Denied }

@Composable
internal fun AvCameraPreview(modifier: Modifier, onFrame: (() -> RgbImage) -> Unit) {
    val device = remember { backCamera() }
    var access by remember { mutableStateOf(CameraAccess.Asking) }
    LaunchedEffect(Unit) {
        val allowed = suspendCancellableCoroutine { continuation ->
            AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { if (continuation.isActive) continuation.resume(it) }
        }
        access = if (allowed) CameraAccess.Allowed else CameraAccess.Denied
    }
    val message = when {
        device == null -> "This device has no camera. Use the sample image."
        access == CameraAccess.Denied -> "Allow camera access in Settings to scan."
        else -> null
    }
    if (device == null || access != CameraAccess.Allowed) {
        Box(modifier, Alignment.Center) { message?.let { Text(it, color = Color.White) } }
        return
    }

    val currentOnFrame by rememberUpdatedState(onFrame)
    val camera = remember { CameraSession(device) { currentOnFrame(it) } }
    DisposableEffect(camera) {
        camera.start()
        onDispose(camera::stop)
    }
    UIKitView(factory = { PreviewView(camera.session) }, modifier = modifier)
}

private class PreviewView(session: AVCaptureSession) : UIView(CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    private val previewLayer = AVCaptureVideoPreviewLayer(session = session).apply {
        videoGravity = AVLayerVideoGravityResizeAspect
    }

    init {
        layer.addSublayer(previewLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        previewLayer.frame = bounds
        CATransaction.commit()
    }
}

/**
 * A camera made of several lenses comes first, because it can change lens by itself. The main lens of a recent
 * iPhone can't focus closer than about 20 cm, and the ultra-wide lens takes over below that.
 */
private fun backCamera(): AVCaptureDevice? =
    listOf(
        AVCaptureDeviceTypeBuiltInTripleCamera,
        AVCaptureDeviceTypeBuiltInDualWideCamera,
        AVCaptureDeviceTypeBuiltInDualCamera,
        AVCaptureDeviceTypeBuiltInWideAngleCamera,
    ).firstNotNullOfOrNull {
        AVCaptureDevice.defaultDeviceWithDeviceType(it, AVMediaTypeVideo, AVCaptureDevicePositionBack)
    } ?: AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)

private class CameraSession(device: AVCaptureDevice, onFrame: (() -> RgbImage) -> Unit) {
    val session = AVCaptureSession()

    // startRunning blocks, and AVFoundation wants one queue for setup, so neither belongs on the main thread.
    private val sessionQueue = dispatch_queue_create("dev.ocrscanner.session", null)
    private val frameQueue = dispatch_queue_create("dev.ocrscanner.frames", null)

    // AVCaptureVideoDataOutput keeps only a weak reference to its delegate. This one keeps it alive.
    private val receiver = FrameReceiver(onFrame)

    init {
        session.beginConfiguration()
        session.sessionPreset = AVCaptureSessionPresetPhoto // 4:3, but with small, preview-sized frames
        AVCaptureDeviceInput.deviceInputWithDevice(device, null)
            ?.let { if (session.canAddInput(it)) session.addInput(it) }
        device.useSharperFrames()
        val output = AVCaptureVideoDataOutput().apply {
            val formatKey = CFBridgingRelease(CFRetain(kCVPixelBufferPixelFormatTypeKey))
            videoSettings = mapOf(formatKey to kCVPixelFormatType_32BGRA)
            alwaysDiscardsLateVideoFrames = true
            setSampleBufferDelegate(receiver, frameQueue)
        }
        if (session.canAddOutput(output)) session.addOutput(output)
        output.connectionWithMediaType(AVMediaTypeVideo)?.videoOrientation = AVCaptureVideoOrientationPortrait
        session.commitConfiguration()
        device.focusAndZoom() // Last, because a new format or preset resets the zoom.
    }

    fun start() = dispatch_async(sessionQueue) { session.startRunning() }

    fun stop() = dispatch_async(sessionQueue) { session.stopRunning() }
}

/** Thin barcode bars need more pixels than the photo preset gives. Keeps the preset if there is no better format. */
private fun AVCaptureDevice.useSharperFrames() {
    val format = formats.filterIsInstance<AVCaptureDeviceFormat>()
        .filter { it.width <= 2592 && it.width * 3 == it.height * 4 }
        .maxByOrNull { it.width } ?: return
    if (!lockForConfiguration(null)) return
    activeFormat = format // Also switches the session from its preset to this format.
    unlockForConfiguration()
}

private val AVCaptureDeviceFormat.width get() = CMVideoFormatDescriptionGetDimensions(formatDescription).useContents { width }
private val AVCaptureDeviceFormat.height get() = CMVideoFormatDescriptionGetDimensions(formatDescription).useContents { height }

private fun AVCaptureDevice.focusAndZoom() {
    if (!lockForConfiguration(null)) return
    if (isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) focusMode = AVCaptureFocusModeContinuousAutoFocus
    if (isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) {
        exposureMode = AVCaptureExposureModeContinuousAutoExposure
    }
    // Zoom 1 is the widest lens. When that is the ultra-wide, the usual "1x" view starts where the main lens takes over.
    val widest = constituentDevices.firstOrNull() as? AVCaptureDevice
    if (widest?.deviceType == AVCaptureDeviceTypeBuiltInUltraWideCamera) {
        (virtualDeviceSwitchOverVideoZoomFactors.firstOrNull() as? NSNumber)?.let { videoZoomFactor = it.doubleValue }
    }
    unlockForConfiguration()
}

private class FrameReceiver(private val onFrame: (() -> RgbImage) -> Unit) :
    NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {

    override fun captureOutput(
        output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection,
    ) {
        autoreleasepool {
            val buffer = CMSampleBufferGetImageBuffer(didOutputSampleBuffer) ?: return
            onFrame { buffer.toRgbImage() }
        }
    }
}

/** The camera reuses this memory, so copy the pixels out. */
private fun CVImageBufferRef.toRgbImage(): RgbImage {
    CVPixelBufferLockBaseAddress(this, kCVPixelBufferLock_ReadOnly)
    try {
        val width = CVPixelBufferGetWidth(this).toInt()
        val height = CVPixelBufferGetHeight(this).toInt()
        val stride = CVPixelBufferGetBytesPerRow(this).toLong()
        val base = checkNotNull(CVPixelBufferGetBaseAddress(this)) { "Empty camera frame" }.reinterpret<ByteVar>()
        val pixels = IntArray(width * height)
        pixels.usePinned { pinned ->
            // Rows can have padding at the end, so copy them one at a time.
            for (y in 0 until height) {
                memcpy(pinned.addressOf(y * width), base + y * stride, (width * 4).toULong())
            }
        }
        return RgbImage(width, height, pixels)
    } finally {
        CVPixelBufferUnlockBaseAddress(this, kCVPixelBufferLock_ReadOnly)
    }
}
