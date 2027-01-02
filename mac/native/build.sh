#!/bin/bash
# Builds TinyASR + the JNI bridge (+ mac_helper.mm on a Mac) into $1/libvoxnote.(dylib|so)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
engine="$here/../../engine-tinyasr/src/main"
out="$1"; mkdir -p "$out"
work="$out/../native-work"; mkdir -p "$work"
export PATH="$HOME/.cargo/bin:$PATH"
if [ "$(uname)" = Darwin ]; then
  export MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-12.0}"
  cargo build --release --locked --features c-api --manifest-path "$engine/rust/Cargo.toml" --target-dir "$work/cargo"
  clang++ -std=c++17 -O2 -fobjc-arc -fvisibility=hidden -dynamiclib -mmacosx-version-min="$MACOSX_DEPLOYMENT_TARGET" \
    -I"$engine/rust/include" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" \
    "$engine/cpp/tiny_jni.cpp" "$here/mac_helper.mm" "$work/cargo/release/libtinyasr.a" \
    -framework Cocoa -framework AVFoundation -Wl,-dead_strip -install_name @rpath/libvoxnote.dylib -o "$out/libvoxnote.dylib"
else
  cargo build --release --locked --features c-api --manifest-path "$engine/rust/Cargo.toml" --target-dir "$work/cargo"
  g++ -std=c++17 -O2 -fPIC -fvisibility=hidden -shared \
    -I"$engine/rust/include" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    "$engine/cpp/tiny_jni.cpp" "$work/cargo/release/libtinyasr.a" -Wl,--exclude-libs,ALL -lpthread -ldl -lm -o "$out/libvoxnote.so"
fi
