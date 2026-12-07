#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${ANDROID_HOME:=/Users/blacksoil/.re-tools/sdk}"
: "${ANDROID_NDK_HOME:=$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -n 1)}"
[ -d "$ANDROID_NDK_HOME" ] || { echo "Android NDK not found under $ANDROID_HOME/ndk" >&2; exit 1; }

PREBUILT="$(ls -d "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt"/* | head -n 1)"
CC="$PREBUILT/bin/aarch64-linux-android29-clang"
AR="$PREBUILT/bin/llvm-ar"
STRIP="$PREBUILT/bin/llvm-strip"
[ -x "$CC" ] || { echo "NDK clang not found: $CC" >&2; exit 1; }

export CC_aarch64_linux_android="$CC"
export AR_aarch64_linux_android="$AR"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC"

cargo build --manifest-path "$ROOT/native/airbridged/Cargo.toml" \
  --target aarch64-linux-android --release

mkdir -p "$ROOT/dist"
BIN="$ROOT/native/airbridged/target/aarch64-linux-android/release/airbridged"
cp "$BIN" "$ROOT/dist/airbridged"
"$STRIP" "$ROOT/dist/airbridged"
ls -lh "$ROOT/dist/airbridged"
