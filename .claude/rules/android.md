---
paths:
  - "android/**/*.kt"
  - "android/**/*.kts"
  - "android/**/*.xml"
  - "android/**/*.pro"
---
# Android rules (loaded when Android files are touched)
- UI is classic Views/XML. Do not introduce Compose, new UI frameworks or navigation libraries.
- Navigation = custom pie/fan (`ui/navigation/QuarterDonutNavView.kt`, `NavigationManager.kt`):
  approved product decision. Review changes for regressions, not redesign.
- compileSdk/targetSdk 36 are fixed. Media3 is pinned at 1.9.4 by decision (not an SDK constraint).
  targetSdk 35+ enforces edge-to-edge: check Views inset handling on UI changes. Predictive back is
  enabled: Back goes through `backCallback`, which is enabled only while `BackPolicy.appHandlesBack`
  is true, so call `updateBackEnabled()` on any state change that affects Back.
- Main thread: no blocking I/O, playlist parsing, possibly-blocking FFI calls, disk or network work.
  Coroutines with lifecycle-aware scopes; check cancellation and Activity/View leaks.
- `android/app/src/generated/uniffi/**` is generated and read-only. FFI changes need a coordinated,
  user-approved binding regeneration.
- `ZincPlatform.init(context)` must precede the first Rust network call (`ZincApplication.onCreate`).
- Release uses R8 (`isMinifyEnabled = true`): keep rules for JNA, UniFFI, `org.rustls.platformverifier`
  and the JNI entry point live in `proguard-rules.pro`. Flag rename/reflection risks.
- JVM unit tests load the HOST lib from `rust/target/debug` via `jna.library.path`: build it first
  (`cargo build -p zinc-ffi`) or tests fail with UnsatisfiedLinkError.
