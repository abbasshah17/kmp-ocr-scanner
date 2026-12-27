package dev.ocrscanner.ocr

/** A dense float tensor. [data] may be longer than the shape needs when a buffer is reused. */
class FloatTensor(val data: FloatArray, val shape: IntArray)

/** One loaded model. Holds native memory, so it must be closed. */
interface ModelSession : AutoCloseable {
    fun run(input: FloatTensor): FloatTensor
}

/** Loads models. Implemented with ONNX Runtime on every platform. */
interface InferenceEngine {
    suspend fun open(model: ModelFile): ModelSession
}

enum class ModelFile(val fileName: String) {
    Detector("ppocrv6_small_det.onnx"),
    Recognizer("ppocrv6_small_rec.onnx"),
}
