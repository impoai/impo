#!/bin/bash
set -eu
src=$(cd "$1" && pwd)
out=$(mkdir -p "$2" && cd "$2" && pwd)
base=$(cd "$(dirname "$0")" && pwd)
revision=388ffb2eb7d3ba39d9c6b39272f2d6a47b1dc454
test "$(git -C "$src" rev-parse HEAD)" = "$revision"
git -C "$src" diff --quiet HEAD -- src include Cargo.toml
cd "$src"
export RUSTFLAGS="--remap-path-prefix=$src=/tinyasr --remap-path-prefix=$(rustc --print sysroot)=/rust --remap-path-prefix=$HOME=/build"
export CARGO_TARGET_DIR="$out/cargo"
tools=$(echo "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin)
function package_arch {
    abi="$1"
    arch="$2"
    clang="$3"
    local flags="$RUSTFLAGS"
    if [ "$abi" = armeabi-v7a ]; then flags="$flags -C target-feature=+neon"; fi
    RUSTFLAGS="$flags" cargo build --offline --release --features c-api --target "$arch"
    mkdir -p "$out/libs/$abi"
    "$tools/${clang}28-clang" -Os -fPIC -shared -fvisibility=hidden -fstack-protector-strong \
        -ffile-prefix-map="$base=/bridge" -Iinclude "$base/android.c" "$out/cargo/$arch/release/libtinyasr.a" \
        -Wl,-soname,libimpotiny.so -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL \
        -Wl,--gc-sections -Wl,--no-undefined -Wl,-z,relro,-z,now -s -ldl -lm -llog -o "$out/libs/$abi/libimpotiny.so"
}
package_arch arm64-v8a aarch64-linux-android aarch64-linux-android
package_arch armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi
package_arch x86 i686-linux-android i686-linux-android
package_arch x86_64 x86_64-linux-android x86_64-linux-android
cp LICENSE "$out/LICENSE.txt"
cp "$(rustc --print sysroot)/share/doc/rust/COPYRIGHT-library.html" "$out/RUST-NOTICES.html"
cd "$out"
zip -qXr android.zip libs LICENSE.txt RUST-NOTICES.html
shasum -a 256 android.zip
