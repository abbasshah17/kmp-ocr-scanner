#!/bin/sh
# Downloads Microsoft's ONNX Runtime library for iOS into Frameworks/. Run once before opening Xcode.
# It comes from the NuGet package because the CocoaPods and Swift package downloads stopped working
# in November 2026 (microsoft/onnxruntime#34408).
set -eu
cd "$(dirname "$0")"
VERSION=1.32.0
SHA256=a9150bc2992cbbb6722070da9910e1ffa989a8bfc67bdd5bb8e745ca755641db
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

curl -fL --progress-bar -o "$WORK/ort.zip" \
  "https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/$VERSION/microsoft.ml.onnxruntime.$VERSION.nupkg"
echo "$SHA256  $WORK/ort.zip" | shasum -a 256 -c -
unzip -q "$WORK/ort.zip" "runtimes/ios/native/onnxruntime.xcframework.zip" -d "$WORK"
unzip -q "$WORK/runtimes/ios/native/onnxruntime.xcframework.zip" -d "$WORK/out"
rm -rf Frameworks/onnxruntime.xcframework
mv "$WORK/out/onnxruntime.xcframework" Frameworks/
echo "ONNX Runtime $VERSION is ready."
