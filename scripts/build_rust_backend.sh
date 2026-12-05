#!/usr/bin/env bash
# Stage Rust libraries and UniFFI bindings for the Rust backend, the app's only backend.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
RUST_BACKEND_DIR="$PROJECT_DIR/rust_backend"
PLATFORM="${1:-host}"

case "$PLATFORM" in
  host|android) ;;
  *) echo "Usage: bash scripts/build_rust_backend.sh [host|android]" >&2; exit 1 ;;
esac

cd "$RUST_BACKEND_DIR"
export CARGO_TARGET_DIR="$RUST_BACKEND_DIR/target"
# Trim unused subsystems from the bundled SQLite on every platform, while
# preserving FTS5/trigram, JSON1, WAL, and triggers.
BUNDLED_SQLITE_FLAGS="-USQLITE_ENABLE_FTS3 -USQLITE_ENABLE_FTS3_PARENTHESIS -USQLITE_ENABLE_RTREE -USQLITE_ENABLE_MATH_FUNCTIONS -DSQLITE_OMIT_LOAD_EXTENSION -DSQLITE_OMIT_DEPRECATED -DSQLITE_OMIT_UTF16 -DSQLITE_OMIT_GET_TABLE -DSQLITE_OMIT_SHARED_CACHE -DSQLITE_OMIT_COMPLETE -DSQLITE_OMIT_TCL_VARIABLE"
export LIBSQLITE3_FLAGS="${LIBSQLITE3_FLAGS:-} $BUNDLED_SQLITE_FLAGS"
# AES 0.9 detects ARM64 AES at runtime and retains the software fallback;
# do not force target-feature=+aes on Android.


case "$(uname -s)" in
  Darwin)
    HOST_LIBRARY="$CARGO_TARGET_DIR/release/libmornye_mobile.dylib"
    # Keep cc-rs (QuickJS) and Rust compatible with the host executable.
    export MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-11.0}"
    ;;
  Linux) HOST_LIBRARY="$CARGO_TARGET_DIR/release/libmornye_mobile.so" ;;
  *) echo "Error: use macOS or Linux for this build script." >&2; exit 1 ;;
esac

# Build separately from bindgen so CLI and cargo-metadata features are not
# enabled in the shipped library through Cargo's workspace feature unification.
cargo build --locked --release -p mornye-mobile
# Bindgen discovers the crate's uniffi.toml through Cargo metadata.
cargo run --locked -p mornye-bindgen -- generate \
  --library "$HOST_LIBRARY" \
  --language kotlin \
  --out-dir "$CARGO_TARGET_DIR/bindings/kotlin" \
  --no-format

if [[ "$PLATFORM" == "android" ]]; then
  if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    echo "Error: set ANDROID_NDK_HOME to Android NDK 30.0.16248370." >&2
    exit 1
  fi
  case "$(uname -s)" in
    Darwin) NDK_HOST="darwin-x86_64" ;;
    Linux) NDK_HOST="linux-x86_64" ;;
  esac
  NDK_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$NDK_HOST/bin"
  NDK_SYSROOT="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$NDK_HOST/sysroot"
  ANDROID_TARGET=aarch64-linux-android
  ANDROID_LINKER="$NDK_BIN/aarch64-linux-android24-clang"

  if [[ ! -x "$ANDROID_LINKER" ]]; then
    echo "Error: Android API 24 linker was not found: $ANDROID_LINKER" >&2
    exit 1
  fi

  rustup target add "$ANDROID_TARGET"
  # No -O flag here: C code takes its level from the Cargo profile of its crate.
  export CFLAGS_aarch64_linux_android="${CFLAGS_aarch64_linux_android:-} -fvisibility=hidden -ffunction-sections -fdata-sections"
  # QuickJS is compiled C. Configure cc-rs and libclang for the same
  # target/API as Rust; the host SDK cannot supply Android headers or ABI
  # layouts.
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_LINKER"
  export CC_aarch64_linux_android="$ANDROID_LINKER"
  export AR_aarch64_linux_android="$NDK_BIN/llvm-ar"
  export BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android="--sysroot=\"$NDK_SYSROOT\" --target=aarch64-linux-android24"
  # Align ELF segments for 16 KB pages, pack relocations (Android API 23+),
  # and fold identical functions whose addresses are not significant.
  # Keep APS2 rather than RELR, which requires API 28; our minimum is API 24.
  cargo rustc --locked --release -p mornye-mobile --lib --target "$ANDROID_TARGET" -- \
    -C link-arg=-Wl,-z,max-page-size=16384 \
    -C link-arg=-Wl,--pack-dyn-relocs=android \
    -C link-arg=-Wl,--icf=safe
  mkdir -p "$CARGO_TARGET_DIR/android/jniLibs/arm64-v8a"
  cp "$CARGO_TARGET_DIR/$ANDROID_TARGET/release/libmornye_mobile.so" \
    "$CARGO_TARGET_DIR/android/jniLibs/arm64-v8a/"
fi

echo "Rust $PLATFORM artifacts are staged in $CARGO_TARGET_DIR."
