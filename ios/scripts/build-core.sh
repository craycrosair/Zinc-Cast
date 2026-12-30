#!/bin/bash
# The Rust core for iPhone and for the simulator on Apple chips, as ios/Build/ZincCoreFFI.xcframework.
# macOS with Xcode and rustup. The bindings in rust/bindings/swift are used as they are, never regenerated.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/ios/Build"
export IPHONEOS_DEPLOYMENT_TARGET=17.0
cd "$root/rust"
rustup toolchain install
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
for target in ${TARGETS:-aarch64-apple-ios aarch64-apple-ios-sim}; do
  cargo rustc -p zinc-ffi --lib --crate-type staticlib --release --locked --target "$target"
done
headers="$out/headers"
rm -rf "$root/ios/Build/ZincCoreFFI.xcframework" "$root/ios/Build/headers"
mkdir -p "$headers"
cp "$root/rust/bindings/swift/ZincCoreFFI.h" "$headers/"
cp "$root/rust/bindings/swift/ZincCoreFFI.modulemap" "$headers/module.modulemap"
args=()
for target in ${TARGETS:-aarch64-apple-ios aarch64-apple-ios-sim}; do
  args+=(-library "$root/rust/target/$target/release/libzinc_ffi.a" -headers "$headers")
done
xcodebuild -create-xcframework "${args[@]}" -output "$out/ZincCoreFFI.xcframework"
