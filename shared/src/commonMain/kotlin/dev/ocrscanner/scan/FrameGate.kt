package dev.ocrscanner.scan

import dev.ocrscanner.image.RgbImage
import kotlin.concurrent.Volatile
import kotlinx.coroutines.channels.Channel

/**
 * Backpressure for the live camera. A frame is only taken when a reader is waiting for one, so a slow
 * model never builds a queue, and frames nobody has time for are never copied.
 *
 * Meant for one camera thread calling [offer] and one reader calling [next].
 */
class FrameGate {
    private val frames = Channel<RgbImage>(Channel.CONFLATED)

    @Volatile
    private var wanted = false

    /** Waits for a frame taken after this call. */
    suspend fun next(): RgbImage {
        frames.tryReceive() // Left behind if an earlier wait was cancelled.
        wanted = true
        try {
            return frames.receive()
        } finally {
            wanted = false
        }
    }

    fun offer(frame: () -> RgbImage) {
        if (!wanted) return
        wanted = false
        frames.trySend(frame())
    }
}
