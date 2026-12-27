package dev.ocrscanner.scan

import dev.ocrscanner.image.RgbImage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Backpressure for the live camera. Keeps only the newest frame while the model is busy, so the
 * scanner shows what the camera sees now instead of working through a growing queue.
 */
class FrameGate {
    private val frames = Channel<RgbImage>(Channel.CONFLATED)

    val latest: Flow<RgbImage> = frames.receiveAsFlow()

    fun offer(frame: RgbImage) {
        frames.trySend(frame)
    }
}
