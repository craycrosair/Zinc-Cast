---
paths:
  - "android/app/src/test/**"
  - "android/app/src/androidTest/**"
  - "rust/**/tests/**"
  - "docs/evidence/**"
  - "phase0/**"
---
# Testing & evidence rules (loaded for tests and evidence)
- Evidence levels, never conflated: environment check < compiles < unit tests < instrumentation <
  emulator (LDPlayer: x86_64 + ARM translation, Android 14) < physical device < real TV / cast target.
- Historical results in docs and handovers are NOT current verification: re-run and record.
- Record the exact command, exit code, counts (passed/failed/ignored) and filtered failure output.
- Never weaken, skip or edit a test to obtain green. Report the failure instead.
- Never delete or regenerate files under `docs/evidence/` or `phase0/` (historical evidence).
- Device tests: confirm the `adb devices` target and its type before claiming device results.
