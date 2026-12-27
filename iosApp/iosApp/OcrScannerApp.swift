import Shared
import SwiftUI

@main
struct OcrScannerApp: App {
    var body: some Scene {
        WindowGroup {
            ScannerView().ignoresSafeArea()
        }
    }
}

private struct ScannerView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController(runtime: SwiftOnnxRuntime())
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
