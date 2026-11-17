#!/usr/bin/env bash
# Generates UniFFI bindings from the compiled zinc-ffi library (library mode).
#   Kotlin -> android/app/src/generated/uniffi/   (compiled into the Android app)
#   Swift  -> rust/bindings/swift/                (for the future iOS app; not compiled here)
set -euo pipefail
RUST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT_DIR="$(cd "$RUST_DIR/.." && pwd)"
cd "$RUST_DIR"

cargo build -p zinc-ffi
cargo build -p zinc-ffi --features bindgen --bin uniffi-bindgen
LIB="$RUST_DIR/target/debug/libzinc_ffi.so"

KOTLIN_OUT="$ROOT_DIR/android/app/src/generated/uniffi"
SWIFT_OUT="$RUST_DIR/bindings/swift"
rm -rf "$KOTLIN_OUT" "$SWIFT_OUT"
mkdir -p "$KOTLIN_OUT" "$SWIFT_OUT"

./target/debug/uniffi-bindgen generate "$LIB" --language kotlin --out-dir "$KOTLIN_OUT" --no-format
./target/debug/uniffi-bindgen generate "$LIB" --language swift  --out-dir "$SWIFT_OUT"  --no-format

echo "Kotlin bindings: $(find "$KOTLIN_OUT" -name '*.kt')"
echo "Swift bindings:  $(ls "$SWIFT_OUT")"
