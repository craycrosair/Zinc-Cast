---
name: zc-safe-verify
description: Zinc Cast safe build/test verification steps that replace build.sh without regenerating bindings or touching jniLibs. Use when asked to verify Rust or Android builds/tests.
---
# Zinc Cast safe verification

Run only the steps the task approved, in this order, sequentially (never Rust and Gradle in
parallel: 7.8 GB RAM). Stop at the first failure and report filtered output.
Never: `build.sh`, `gen-bindings.sh`, `clean`, `assemble*`/`bundle*`/`install*` (until a keystore
decision is recorded). All commands start from `~/zc`.

1. Format (writes nothing):
   `cd rust && cargo fmt --all --check`
2. Lint (writes gitignored `rust/target`):
   `cd rust && cargo clippy --workspace --all-targets -- -D warnings 2>&1 | tail -30`
3. Rust tests:
   `cd rust && cargo test --workspace 2>&1 | grep -E "^test result|FAILED|panicked"`
4. Advisories and policy (network: advisory DB under `~/.cargo`):
   `cd rust && cargo audit` then `cd rust && cargo deny check`
5. Host FFI library for JVM tests (`rust/target/debug`):
   `cd rust && cargo build -p zinc-ffi`
6. Android unit tests (build dirs, `~/.gradle`):
   `cd android && ./gradlew testDebugUnitTest -q 2>&1 | tail -40`
7. Android lint (requires JDK 21; AGP 9.3.1 lint crashes on JDK 17):
   `cd android && ./gradlew lintDebug -q 2>&1 | tail -40`
8. Optional cross-build check (output OUTSIDE the repo):
   `cd rust && cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -t x86 -o ~/ZincCast-Setup/out/jniLibs build --release -p zinc-ffi`
   then `readelf -lW <so> | grep LOAD` — 64-bit ABIs must show alignment `0x4000`.

Report one line per step: command, exit code, passed/failed/ignored, key failure lines, evidence level.
After the steps, `git --no-optional-locks status --porcelain | wc -l` must be unchanged (build outputs
are gitignored); report any difference.
