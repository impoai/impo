#!/bin/bash
# Build the small native library only. Language packs are installed separately.
set -eu
src=$(cd "$1" && pwd)
out=$(mkdir -p "$2" && cd "$2" && pwd)
revision=388ffb2eb7d3ba39d9c6b39272f2d6a47b1dc454
test "$(git -C "$src" rev-parse HEAD)" = "$revision"
git -C "$src" diff --quiet HEAD -- src include Cargo.toml
test ! -e "$out/CTinyASR.xcframework"
cd "$src"
export IPHONEOS_DEPLOYMENT_TARGET=18.0 MACOSX_DEPLOYMENT_TARGET=12.3
export RUSTFLAGS="--remap-path-prefix=$src=/tinyasr --remap-path-prefix=$(rustc --print sysroot)=/rust --remap-path-prefix=$HOME=/build"
export CARGO_TARGET_DIR="$out/cargo"
for arch in aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios aarch64-apple-ios-macabi x86_64-apple-ios-macabi aarch64-apple-darwin x86_64-apple-darwin; do
  cargo build --offline --release --features c-api --target "$arch"
  cp "$out/cargo/$arch/release/libtinyasr.a" "$out/$arch.a"
  xcrun strip -S -x "$out/$arch.a"
done
mkdir -p "$out/Headers"
cp include/tinyasr.h "$out/Headers"
echo 'module CTinyASR { header "tinyasr.h" export * }' > "$out/Headers/module.modulemap"
cd "$out"
mkdir -p device simulator catalyst mac
cp aarch64-apple-ios.a device/libCTinyASR.a
xcrun lipo -create aarch64-apple-ios-sim.a x86_64-apple-ios.a -output simulator/libCTinyASR.a
xcrun lipo -create aarch64-apple-ios-macabi.a x86_64-apple-ios-macabi.a -output catalyst/libCTinyASR.a
xcrun lipo -create aarch64-apple-darwin.a x86_64-apple-darwin.a -output mac/libCTinyASR.a
xcodebuild -create-xcframework -output CTinyASR.xcframework \
  -library device/libCTinyASR.a -headers Headers \
  -library simulator/libCTinyASR.a -headers Headers \
  -library catalyst/libCTinyASR.a -headers Headers \
  -library mac/libCTinyASR.a -headers Headers
cp "$src/LICENSE" CTinyASR.xcframework/LICENSE.txt
cp "$(rustc --print sysroot)/share/doc/rust/COPYRIGHT-library.html" CTinyASR.xcframework/RUST-NOTICES.html
zip -qXr CTinyASR.zip CTinyASR.xcframework
shasum -a 256 CTinyASR.zip
