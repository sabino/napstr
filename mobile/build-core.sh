#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${NDK_HOME:?Set NDK_HOME to the Android NDK directory}"
bin="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$PWD/../standalone/target}"
export CARGO_PROFILE_DEV_DEBUG=0 CARGO_INCREMENTAL=0
for arch in "${@:-aarch64}"; do
  case "$arch" in
    aarch64) abi=arm64-v8a ;;
    x86_64) abi=x86_64 ;;
    *) echo "Unsupported target: $arch" >&2; exit 1 ;;
  esac
  export "CC_${arch}_linux_android=$bin/$arch-linux-android24-clang"
  export "CXX_${arch}_linux_android=$bin/$arch-linux-android24-clang++"
  export "AR_${arch}_linux_android=$bin/llvm-ar"
  export "CARGO_TARGET_${arch^^}_LINUX_ANDROID_LINKER=$bin/$arch-linux-android24-clang"
  cargo build --lib --locked --manifest-path ../standalone/Cargo.toml --features mobile --target "$arch-linux-android"
  out="app/src/main/jniLibs/$abi"
  mkdir -p "$out"
  "$bin/llvm-strip" --strip-unneeded "$CARGO_TARGET_DIR/$arch-linux-android/debug/libnapstr_standalone.so" -o "$out/libnapstr_standalone.so"
done
