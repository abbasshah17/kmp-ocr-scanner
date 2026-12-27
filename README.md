# OCR and barcode scanner

A Kotlin Multiplatform and Compose Multiplatform sample that reads labels on the phone, without a network connection.
It ships its own OCR model and can switch to the text reader built into each platform, so the two can be compared.

| | Android | iOS |
|---|---|---|
| Shipped model | PP-OCRv6 small on ONNX Runtime | The same model files and runtime |
| Built-in reader | ML Kit | Apple Vision |
| Barcodes | ML Kit | Apple Vision |
| Camera | CameraX | AVFoundation |
| Minimum OS | API 24 | iOS 16 |

Android starts at API 24 because ONNX Runtime 1.32.0 and CameraX 1.7.0 both require it.

## Run it

You need JDK 21 or later and the Android SDK.

**Tests on a computer**, including the real model on three made-up labels. Pictures of the screen go to
`shared/build/screens`:

    ./gradlew :shared:jvmTest

**Android:**

    ./gradlew :androidApp:installDebug

**iOS**, on a Mac with Xcode 16 or later:

    ./iosApp/fetch-onnxruntime.sh
    open iosApp/iosApp.xcodeproj

Choose your team under Signing & Capabilities, then run. The camera needs a real iPhone.

The script takes ONNX Runtime from Microsoft's NuGet package and checks its hash. The CocoaPods archive host has been
failing since November 2026 (microsoft/onnxruntime#34408).

## How a scan works

1. The camera offers its frames. `FrameGate` only takes one when a reader is free, so a slow model never builds a queue
   and unused frames are never copied.
2. Text and barcodes are read in separate loops. Text is much slower, and tied to it, a barcode would only get one
   chance per text read.
3. `PaddleTextReader` resizes the frame, runs the detector, turns its probability map into rotated boxes, straightens
   each box, runs the recognizer, and decodes the result.
4. Compose draws numbered boxes on the picture and the same numbers in the list. Tapping either one highlights the
   other, and freezes the camera on the frame the result came from.

Everything in steps 1 to 4 is shared, except the camera and the call that runs a model.

| Where | What |
|---|---|
| `shared/src/commonMain/.../ocr` | The OCR pipeline. `InferenceEngine` is the only part each platform supplies |
| `shared/src/commonMain/.../scan` | Scanning, results and frame dropping |
| `shared/src/ortJvmMain` | ONNX Runtime for Android and desktop |
| `shared/src/iosMain` | Vision, AVFoundation, and the interface that Swift implements |
| `iosApp/iosApp/OnnxRuntime` | ONNX Runtime for iOS: a C layer and its Swift wrapper |

## Choices worth knowing

- **iOS goes Kotlin, Swift, C.** The shared framework then builds without ONNX Runtime, and the C layer can be tested
  without a Mac. Tensors cross as `Data`, because Swift reads a Kotlin `FloatArray` one call at a time.
- **Usage reporting.** ONNX Runtime reports usage to Microsoft by default, so the app turns that off. ML Kit on Android
  has its own reporting to Google, which is still on. Images are only read on the phone.
- **English only.** The model knows 18,708 characters. The decoder only allows printable ASCII, so a smudge can't
  become a character from another script.
- **Vision's language correction is off.** It is made for prose, and labels are mostly codes.
- **iOS lets the phone change lens.** An iPhone 16 Pro's main lens can't focus closer than 20 cm, so close barcodes
  were a blur. The app uses the combined camera, which can switch to the ultra-wide lens up close.
- **Barcodes get a second look on iOS.** Near its limit, Vision can miss a barcode one way up and read it on its side.
- **Short barcodes can be misread.** On the tilted test label, the desktop reader (ZXing) also reports an EAN-8 that
  isn't there. A real app should accept only the formats it expects.

## Models

`PP-OCRv6_small_det_onnx` and `PP-OCRv6_small_rec_onnx` from PaddlePaddle on Hugging Face, Apache 2.0, about 31 MB together.
