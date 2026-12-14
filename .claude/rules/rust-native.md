---
paths:
  - "rust/**"
---
# Rust / FFI rules (loaded when rust/ files are touched)
- One Tokio runtime, owned by the engine (ADR-0001). Never enable UniFFI's `tokio` feature or create
  another runtime. Blocking work goes through `spawn_blocking`.
- `uniffi` is pinned `=0.32.2` (library mode, proc-macros). Changing exported types/functions changes
  the Kotlin and Swift bindings and requires user-approved regeneration: flag it, never do it.
- `panic = "unwind"` in release is required (UniFFI catch_unwind). Do not panic across FFI: return
  typed errors (`thiserror`).
- TLS: rustls + ring + rustls-platform-verifier only. Never add OpenSSL or native-tls.
- Toolchain 1.100.0, MSRV 1.89. No dependency bumps or `cargo update` without approval; `deny.toml` governs.
- Android cross-builds (verification only, output OUTSIDE the repo):
  `cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 -o ~/ZincCast-Setup/out/jniLibs build --release -p zinc-ffi`.
  64-bit `.so` must show 16 KB LOAD alignment (`readelf -lW` → `0x4000`).
- Checks: `cargo fmt --all --check`; `cargo clippy --workspace --all-targets -- -D warnings`;
  `cargo test --workspace` (3 network tests are `#[ignore]`).
