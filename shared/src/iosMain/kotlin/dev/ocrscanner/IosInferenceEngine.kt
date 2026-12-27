@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.ocrscanner

import dev.ocrscanner.ocr.FloatTensor
import dev.ocrscanner.ocr.InferenceEngine
import dev.ocrscanner.ocr.ModelFile
import dev.ocrscanner.ocr.ModelSession
import dev.ocrscanner.resources.Res
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.posix.memcpy

/**
 * Implemented in Swift, on top of the C layer in iosApp/OnnxRuntime. Tensors cross as NSData,
 * because reading a Kotlin FloatArray from Swift costs one call per number.
 *
 * Failures are returned as null: a Swift error can't cross into Kotlin through a plain protocol.
 */
interface OnnxRuntimeBridge {
    fun open(path: String): OnnxRuntimeSession?
}

interface OnnxRuntimeSession {
    /** [input] is only valid during the call, so the implementation must copy or finish with it. */
    fun run(input: NSData, shape: List<Int>): OnnxRuntimeOutput?
    fun close()
}

class OnnxRuntimeOutput(val data: NSData, val shape: List<Int>)

internal class IosInferenceEngine(private val runtime: OnnxRuntimeBridge) : InferenceEngine {
    override suspend fun open(model: ModelFile): ModelSession {
        val path = checkNotNull(NSURL.URLWithString(Res.getUri("files/${model.fileName}"))?.path) {
            "${model.fileName} is missing from the app"
        }
        return IosModelSession(checkNotNull(runtime.open(path)) { "Couldn't load ${model.fileName}" })
    }
}

private class IosModelSession(private val session: OnnxRuntimeSession) : ModelSession {
    private var output = FloatArray(0)

    // Each run creates a few megabytes of autoreleased NSData. Without the pool, a live scan
    // would hold them until the thread's own pool drains.
    override fun run(input: FloatTensor): FloatTensor = autoreleasepool {
        val floats = input.shape.fold(1) { a, b -> a * b }
        val result = input.data.usePinned { pinned ->
            val view = NSData.create(
                bytesNoCopy = pinned.addressOf(0),
                length = (floats * Float.SIZE_BYTES).toULong(),
                freeWhenDone = false,
            )
            checkNotNull(session.run(view, input.shape.toList())) { "The model failed to run" }
        }
        val count = result.data.length.toInt() / Float.SIZE_BYTES
        if (output.size < count) output = FloatArray(count)
        output.usePinned { memcpy(it.addressOf(0), result.data.bytes, result.data.length) }
        FloatTensor(output, result.shape.toIntArray())
    }

    override fun close() = session.close()
}
