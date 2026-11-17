# P0-02 Disposable Debug Build Evidence Summary

## 1. Build Invocation Details
- **Exact Invocation Command**: `flutter build apk --debug --verbose`
- **Working Directory**: `/home/kali/zc/phase0/spikes/toolchain-probe`
- **Sub-process Invocation (Gradle)**:
  `[/home/kali/zc/phase0/spikes/toolchain-probe/android/] /home/kali/zc/phase0/spikes/toolchain-probe/android/gradlew --full-stacktrace --info -Pverbose=true -Ptarget-platform=android-arm,android-arm64,android-x64 -Ptarget=lib/main.dart -Pbase-application-name=android.app.Application -Pdart-defines=... assembleDebug`

## 2. Timestamps and Durations
- **Start Timestamp (Recovered from Filesystem Metadata)**:
  - `flutter_build_debug.txt` Birth: `2026-11-16T13:11:44Z` (`2026-11-16 18:41:44 +0530`)
- **Completion Timestamp (Recovered from Filesystem Metadata)**:
  - `app-debug.apk` Modification: `2026-11-16T13:23:08Z` (`2026-11-16 18:53:08 +0530`)
  - `flutter_build_debug.txt` Modification: `2026-11-16T13:23:12Z` (`2026-11-16 18:53:12 +0530`)
- **Internal Wall-clock ISO Timestamps**:
  - *Unavailable*: Flutter verbose log outputs relative delta timestamps (`[  +31 ms]`) rather than absolute ISO 8601 wall-clock timestamps.
- **Elapsed Duration**:
  - Total Flutter execution: `687,533 ms` (~11 minutes 27.5 seconds)
  - Gradle `assembleDebug`: `685.9 s` (`BUILD SUCCESSFUL in 11m 24s`)

## 3. Results and Status
- **Build Result**: `BUILD SUCCESSFUL` (48 actionable tasks: 48 executed)
- **Actual Exit Code**: `0` (confirmed in log: `exiting with code 0`)

## 4. Output Artifact Verification
- **APK Path**: `/home/kali/zc/phase0/spikes/toolchain-probe/build/app/outputs/flutter-apk/app-debug.apk`
- **APK File Size**: `157928688 bytes` (150.6 MiB, ~151 MB)
- **APK SHA-256**: `e414355e8497b153aa1c3785e2188e223e0db4c2425e6637936296a34895e7e7`

## 5. Build Log Reference
- Full raw execution log preserved at: `~/zc/phase0/evidence/P0-02/flutter_build_debug.txt`

