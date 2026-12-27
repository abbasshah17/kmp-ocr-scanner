package dev.ocrscanner.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** ONNX Runtime for Android and desktop. Models load from a path, so they never sit on the Java heap. */
class OnnxEngine(private val threads: Int = 4, private val pathOf: suspend (ModelFile) -> String) : InferenceEngine {
    override suspend fun open(model: ModelFile): ModelSession {
        val environment = OrtEnvironment.getEnvironment()
        environment.setTelemetry(false) // On by default.
        val path = pathOf(model)
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            environment.createSession(path, options)
        }
        return OnnxSession(environment, session)
    }
}

private class OnnxSession(private val environment: OrtEnvironment, private val session: OrtSession) : ModelSession {
    private val inputName = session.inputNames.first()

    // A direct buffer is passed to native code without another copy.
    private var input: FloatBuffer = directBuffer(0)
    private var output = FloatArray(0)

    override fun run(input: FloatTensor): FloatTensor {
        val size = input.shape.fold(1) { a, b -> a * b }
        if (this.input.capacity() < size) this.input = directBuffer(size)
        val buffer = this.input
        buffer.clear()
        buffer.put(input.data, 0, size).flip()
        val shape = LongArray(input.shape.size) { input.shape[it].toLong() }
        OnnxTensor.createTensor(environment, buffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val value = result[0] as OnnxTensor
                val floats = value.floatBuffer
                if (output.size < floats.remaining()) output = FloatArray(floats.remaining())
                floats.get(output, 0, floats.remaining())
                return FloatTensor(output, IntArray(value.info.shape.size) { value.info.shape[it].toInt() })
            }
        }
    }

    override fun close() = session.close()

    private fun directBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
}
