#!/bin/bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
source="$root/ios/third_party/ONNXRuntime"
output="$root/.local/catalyst-onnx"
mkdir -p "$output"
stage="$(mktemp -d "$output/stage.XXXXXX")"
trap 'rm -rf "$stage"' EXIT

url=$(sed -n 's/.*url: "\([^"]*\)".*/\1/p' "$source/Package.swift")
digest=$(sed -n 's/.*checksum: "\([^"]*\)".*/\1/p' "$source/Package.swift")
archive="$output/runtime.zip"
if [[ ! -f "$archive" ]] || ! printf '%s  %s\n' "$digest" "$archive" | shasum -a 256 -c - >/dev/null; then
  curl -fsSL --retry 2 "$url" -o "$stage/runtime.zip"
  printf '%s  %s\n' "$digest" "$stage/runtime.zip" | shasum -a 256 -c -
  mv "$stage/runtime.zip" "$archive"
fi
unzip -q "$archive" -d "$stage/runtime"
framework="$stage/runtime/onnxruntime.xcframework/macos-arm64_x86_64/onnxruntime.framework/Versions/A"
mkdir -p "$stage/headers/onnxruntime" "$stage/Package"
cp -R "$framework/Headers/." "$stage/headers/onnxruntime/"
cp -R "$source/objectivec" "$stage/Package/"
awk '
  /\.binaryTarget\(name: "onnxruntime",/ {
    print "        .binaryTarget(name: \"onnxruntime\", path: \"onnxruntime.xcframework\"),"
    skip = 2
    next
  }
  skip > 0 { skip--; next }
  { print }
' "$source/Package.swift" > "$stage/Package/Package.swift"

xcrun --sdk macosx clang++ -arch arm64 -mmacosx-version-min=15.0 -dynamiclib \
  -framework Foundation -framework CoreML -framework Accelerate \
  -Wl,-install_name,@rpath/libImpoONNXRuntime.dylib \
  -Wl,-exported_symbol,_OrtGetApiBase \
  -Wl,-exported_symbol,_OrtSessionOptionsAppendExecutionProvider_CoreML \
  -Wl,-force_load,"$framework/onnxruntime" -o "$stage/libImpoONNXRuntime.dylib"

xcrun --sdk macosx clang -target arm64-apple-ios18.0-macabi \
  -isysroot "$(xcrun --sdk macosx --show-sdk-path)" -I "$stage/headers" \
  -fvisibility=hidden -c "$source/catalyst-loader.c" -o "$stage/catalyst-loader.o"
xcrun libtool -static "$stage/catalyst-loader.o" -o "$stage/libonnxruntime.a"
xcodebuild -create-xcframework -library "$stage/libonnxruntime.a" -headers "$stage/headers" \
  -output "$stage/Package/onnxruntime.xcframework"

if [[ -d "$output/Package" ]]; then mv "$output/Package" "$stage/previous"; fi
if ! mv "$stage/Package" "$output/Package"; then
  [[ ! -d "$stage/previous" ]] || mv "$stage/previous" "$output/Package"
  exit 1
fi
mv "$stage/libImpoONNXRuntime.dylib" "$output/"
cp "$source/LICENSE" "$output/"
