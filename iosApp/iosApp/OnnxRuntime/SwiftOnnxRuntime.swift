import Foundation
import Shared

/// Gives the shared Kotlin code its ONNX Runtime. The C layer does the work; this converts types.
final class SwiftOnnxRuntime: OnnxRuntimeBridge {
    func open(path: String) -> OnnxRuntimeSession? {
        var error = [CChar](repeating: 0, count: 512)
        guard let session = ocr_session_open(path, 4, &error, error.count) else {
            NSLog("ONNX Runtime couldn't open the model: %@", String(cString: error))
            return nil
        }
        return SwiftOnnxSession(session)
    }
}

private final class SwiftOnnxSession: OnnxRuntimeSession {
    private var session: OpaquePointer?

    init(_ session: OpaquePointer) {
        self.session = session
    }

    deinit {
        close()
    }

    func run(input: Data, shape: [KotlinInt]) -> OnnxRuntimeOutput? {
        guard let session else { return nil }
        var error = [CChar](repeating: 0, count: 512)
        var output = OcrOutput()
        let dimensions = shape.map { $0.int64Value }
        let status = input.withUnsafeBytes { bytes in
            let floats = bytes.bindMemory(to: Float.self)
            return ocr_session_run(session, floats.baseAddress, floats.count, dimensions, dimensions.count,
                                   &output, &error, error.count)
        }
        guard status == 0, let data = output.data else {
            NSLog("ONNX Runtime failed: %@", String(cString: error))
            return nil
        }
        let sizes = withUnsafeBytes(of: output.shape) { Array($0.bindMemory(to: Int64.self).prefix(output.rank)) }

        // Hand the native memory to Data without copying. It is freed when Kotlin lets go of the Data.
        let owned = output
        let result = Data(
            bytesNoCopy: UnsafeMutableRawPointer(mutating: data),
            count: output.count * MemoryLayout<Float>.size,
            deallocator: .custom { _, _ in
                var owned = owned
                ocr_output_free(&owned)
            }
        )
        return OnnxRuntimeOutput(data: result, shape: sizes.map { KotlinInt(int: Int32($0)) })
    }

    func close() {
        if let session { ocr_session_close(session) }
        session = nil
    }
}
