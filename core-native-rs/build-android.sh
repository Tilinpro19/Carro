#!/usr/bin/env bash
# Compila libqdlink_core.so para Android (arm64-v8a y armeabi-v7a) y lo instala en app/src/main/jniLibs/
# Requiere: ANDROID_NDK_HOME (o ANDROID_HOME/ndk/<version>) y targets de rustup instalados.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
JNI_LIBS="$ROOT_DIR/app/src/main/jniLibs"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_HOME:-}" ]] && [[ -d "$ANDROID_HOME/ndk" ]]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME/ndk/"* | sort -V | tail -n 1)"
  else
    echo "ERROR: define ANDROID_NDK_HOME apuntando al Android NDK." >&2
    exit 1
  fi
fi

TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
API="${ANDROID_API:-26}"

build_target() {
  local rust_target="$1"
  local abi="$2"
  local clang_prefix="$3"

  echo "==> Compilando $rust_target ($abi)..."
  rustup target add "$rust_target" >/dev/null 2>&1 || true

  local cc="$TOOLCHAIN/${clang_prefix}${API}-clang"
  local ar="$TOOLCHAIN/llvm-ar"
  local env_target
  env_target="$(echo "$rust_target" | tr '[:lower:]-' '[:upper:]_')"

  env \
    "CARGO_TARGET_${env_target}_LINKER=$cc" \
    "CC_${rust_target}=$cc" \
    "AR_${rust_target}=$ar" \
    cargo build --manifest-path "$SCRIPT_DIR/Cargo.toml" --release --features android --target "$rust_target"

  mkdir -p "$JNI_LIBS/$abi"
  cp "$SCRIPT_DIR/target/$rust_target/release/libqdlink_core.so" "$JNI_LIBS/$abi/libqdlink_core.so"
  ls -lh "$JNI_LIBS/$abi/libqdlink_core.so"
}

build_target "aarch64-linux-android" "arm64-v8a" "aarch64-linux-android"
build_target "armv7-linux-androideabi" "armeabi-v7a" "armv7a-linux-androideabi"

echo "✔ Bibliotecas nativas listas en $JNI_LIBS"
