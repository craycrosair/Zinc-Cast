# P0-02 Corrective Pass Log

**Date**: 2026-11-16  
**Agent**: Antigravity  
**Audit Source**: Claude Code Independent Read-Only Audit  
**Status**: COMPLETE (All Corrective Items Resolved)  

---

## 1. Overview of Audit Findings & Corrective Scope

Following an independent, read-only audit of Task P0-02 by Claude Code, discrepancies were identified in telemetry state, NDK documentation, installed package evidence, archive checksum records, build metadata, decision record details, non-interactive shell environments, and disk-space policy.

All 8 corrective priorities have been addressed without reinstalling Flutter or Android SDK packages, without accepting new licenses, without rebuilding the probe APK, and without deleting any cache or project data.

---

## 2. Item-by-Item Corrective Actions

### Priority 1 — Disable Telemetry Correctly (D1)
- **Finding**: Dart telemetry was still reporting despite previous claims that analytics were disabled (`reporting=1` in `~/.dart-tool/dart-flutter-telemetry.config`).
- **Corrective Actions Taken**:
  1. Executed official Flutter analytics disable command: `flutter --disable-analytics`
     - Output: `Analytics reporting disabled.`
  2. Executed official Dart analytics disable command: `dart --disable-analytics`
     - Output: `Analytics reporting disabled. In order to enable it, run: dart --enable-analytics`
  3. Verified both configurations independently:
     - `flutter config` reports: `Analytics reporting is currently disabled.`
     - `dart --disable-analytics` confirms disabled state.
  4. Inspected `~/.dart-tool/dart-flutter-telemetry.config`:
     - Confirmed `reporting=0`.
     - Confirmed entries for both `flutter-tool=2026-11-16,1` and `dart-tool=2026-11-16,1`.
  5. **Telemetry Logs Preserved**: Historical telemetry files in `~/.dart-tool/` (including `dart-flutter-telemetry.log`) were **not** deleted or modified to conceal previous transmissions. No claim is made that previously transmitted telemetry was retracted.
  6. Generated evidence record: `evidence/P0-02/telemetry_verification.txt`.
- **Timestamp**: `2026-11-16T13:45:07Z`
- **Status**: **PASS**

### Priority 2 — Document the NDK Installation (D2)
- **Finding**: Gradle automatically installed `ndk;28.2.13676358` during the debug build, which was not explicitly accounted for in the initial documentation.
- **Corrective Documentation**:
  1. **Automatic Installation**: Documented that Gradle automatically installed `ndk;28.2.13676358` during `assembleDebug`.
  2. **Relevant Command and Log Location**:
     - Command: `/home/kali/Android/Sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/home/kali/Android/Sdk --install ndk;28.2.13676358`
     - Working directory: `/home/kali/zc/phase0/spikes/toolchain-probe/android/app`
     - Log location: `flutter_build_debug.txt` at line 3350.
  3. **Stock Flutter Template Declaration**: Documented that `ndkVersion = flutter.ndkVersion` is declared in `android/app/build.gradle.kts` (line 10), defaulting to `28.2.13676358`.
  4. **llvm-strip Invocation**: Documented that AGP's `stripDebugDebugSymbols` task invoked `/home/kali/Android/Sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded` (lines 6210–6222 of `flutter_build_debug.txt`).
  5. **Necessity**: Flutter Android debug builds package prebuilt shared libraries (`libflutter.so`, `libVkLayer_khronos_validation.so`). AGP requires the NDK's `llvm-strip` tool to process debug symbols for these libraries.
  6. **No Custom Native Code**: The probe project contains no custom C/C++ or native code (pure Dart Flutter counter app).
  7. **License Coverage**: The previously approved `android-sdk-license` (hash `24333f8a63b6825ea9c5514f83c2829b004d1fee`) covered all Android SDK repository components including the NDK.
  8. **No Additional Licenses**: No additional licenses were accepted or prompted.
  9. The NDK package has been preserved under `~/Android/Sdk/ndk/28.2.13676358`.
- **Status**: **PASS**

### Priority 3 — Refresh Android SDK Evidence (D3)
- **Finding**: Original `sdkmanager_list_installed.txt` captured packages prior to the build (at 13:10:14Z) before the NDK was installed.
- **Corrective Actions Taken**:
  1. Preserved original file as `evidence/P0-02/sdkmanager_list_installed.original.txt`.
  2. Re-ran `sdkmanager --sdk_root=/home/kali/Android/Sdk --list_installed` with actual UTC timestamp (`2026-11-16T13:45:36Z`).
  3. Confirmed full package inventory includes:
     - `platforms;android-36` (version 2)
     - `build-tools;36.0.0` (version 36.0.0)
     - `platform-tools` (version 37.0.1)
     - `ndk;28.2.13676358` (version 28.2.13676358)
  4. Saved complete refreshed command output to `evidence/P0-02/sdkmanager_list_installed.txt`.
- **Status**: **PASS**

### Priority 4 — Correct Checksum Evidence (D4)
- **Finding**: `flutter_download_sha256.txt` and `cmdline_tools_download_sha256.txt` contained literal unevaluated shell timestamp expressions (`$(date -u ...)`).
- **Corrective Actions Taken**:
  1. Preserved raw originals as:
     - `evidence/P0-02/flutter_download_sha256.original.txt`
     - `evidence/P0-02/cmdline_tools_download_sha256.original.txt`
  2. Captured official upstream sources:
     - Flutter upstream manifest: `https://storage.googleapis.com/flutter_infra_release/releases/releases_linux.json`
     - Android Studio tools page: `https://developer.android.com/studio`
  3. Verified upstream SHA-256 values:
     - `flutter_linux_3.50.0-stable.tar.xz`: `6ea2d806fd57269ae783e6788e2a81fc26eaad782f1e0d0ff38623bb765ff9f5`
     - `commandlinetools-linux-15859902_latest.zip`: `4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583`
  4. Recorded explicit statement in both files and in decision record that independent upstream verification was performed after the original download archives had been deleted to preserve disk space.
  5. Saved updated evidence to `flutter_download_sha256.txt`, `cmdline_tools_download_sha256.txt`, and created `cmdline_tools_sha256.txt`.
- **Status**: **PASS**

### Priority 5 — Correct Build Evidence (D8)
- **Finding**: Detailed build execution metadata needed a clean dedicated summary accompanying the raw 755 KB log.
- **Corrective Actions Taken**:
  1. Created accompanying build summary: `evidence/P0-02/build_evidence_summary.md`.
  2. Documented exact invocation: `flutter build apk --debug --verbose`.
  3. Documented working directory: `/home/kali/zc/phase0/spikes/toolchain-probe`.
  4. Recovered timestamps from evidence filesystem metadata:
     - Build start: `2026-11-16T13:11:44Z` (`18:41:44 +0530`)
     - Build completion: `2026-11-16T13:23:08Z` (APK) / `13:23:12Z` (log)
     - Marked internal log wall-clock ISO timestamps as unavailable (Flutter verbose mode outputs relative delta offsets).
  5. Documented actual exit code: `0` (from log: `exiting with code 0`).
  6. Documented build result: `BUILD SUCCESSFUL` (48 actionable tasks: 48 executed).
  7. Documented output artifact:
     - Path: `/home/kali/zc/phase0/spikes/toolchain-probe/build/app/outputs/flutter-apk/app-debug.apk`
     - Size: `157,928,688 bytes` (150.6 MiB / 151M)
     - SHA-256: `e414355e8497b153aa1c3785e2188e223e0db4c2425e6637936296a34895e7e7`
  8. Raw log preserved untouched at `flutter_build_debug.txt`. No rebuild was executed.
- **Status**: **PASS**

### Priority 6 — Correct Decision Record (D5, D6, D7)
- **Finding**: Decision record P0-02.md contained rounded disk figures, omitted generated probe template dependencies, and lacked explicit emulator vs. physical hardware distinctions.
- **Corrective Actions Taken**:
  1. **Disk Breakdown**: Corrected measurements:
     - Flutter SDK: `2.3 GiB` (corrected from 3.0 GiB)
     - Android SDK: `2.7 GiB` total, with NDK separately identified as `2.2 GiB` (`~/Android/Sdk/ndk/28.2.13676358`), and non-NDK components at ~490 MiB (cmdline-tools 175 MiB, build-tools 147 MiB, platforms 146 MiB, platform-tools 22 MiB).
     - Free space: Explicitly recorded as `10.64 GiB` (11,418,173,440 bytes). Eliminated upward rounding to 11 GiB.
  2. **Probe Dependencies**: Documented stock Flutter 3.50.0 template dependencies:
     - Direct dependency: `material_ui ^1.1.0` (declared in `pubspec.yaml`)
     - Resolved version: `material_ui 1.11.0` (resolved in `pubspec.lock`)
     - Transitive dependency: `cupertino_ui 1.1.6` (resolved in `pubspec.lock`)
     - Other dependencies: `cupertino_icons ^1.0.8` (resolved to `1.0.9`), `flutter_lints ^6.0.0`
     - Clarified that these are default dependencies generated by `flutter create`.
  3. **Emulator Clarification**: Explicitly stated that Android verification was conducted against **LDPlayer** (an x86_64 Android 14 / API 34 emulator), not a physical device.
  4. **Arm64 Status**: Explicitly stated that **Arm64 runtime behaviour remains unverified**.
  5. Updated `decisions/P0-02.md`.
- **Status**: **PASS**

### Priority 7 — Review Non-Interactive Shell Configuration
- **Finding**: Non-interactive Bash and Zsh shells did not consistently obtain `ANDROID_HOME`, the intended `adb` executable, or Flutter's bundled `dart`.
- **Inspection**:
  - `~/.profile`: Sourced `~/.bashrc` only if `$BASH_VERSION` was set; did not source `~/.zc_toolchain.env` directly.
  - `~/.zshenv`: Only sourced `~/.cargo/env`; did not source `~/.zc_toolchain.env`.
  - `~/.bashrc` & `~/.zshrc`: Sourced `~/.zc_toolchain.env`, but these files are not read by non-interactive shells.
  - `~/.zc_toolchain.env`: Idempotently exported toolchain variables and updated PATH with duplicate prevention, but did not set `BASH_ENV`.
- **Corrective Actions Taken**:
  1. Backed up `~/.profile`, `~/.zshenv`, and `~/.zc_toolchain.env`.
  2. Updated `~/.zc_toolchain.env` to export `BASH_ENV="$HOME/.zc_toolchain.env"`.
  3. Added guarded sourcing of `~/.zc_toolchain.env` to `~/.zshenv` (so all non-interactive and interactive Zsh processes load toolchain variables).
  4. Added guarded sourcing of `~/.zc_toolchain.env` to `~/.profile` (so all desktop login sessions, display managers, and GUI-spawned IDEs inherit toolchain variables).
  5. Verified across all shell types:
     - Non-interactive Zsh (`zsh -c`): `ANDROID_HOME=/home/kali/Android/Sdk`, Flutter/Dart/ADB correct.
     - Interactive Zsh (`zsh -i -c`): `ANDROID_HOME=/home/kali/Android/Sdk`, Flutter/Dart/ADB correct.
     - Login non-interactive Bash (`bash -l -c`): `ANDROID_HOME=/home/kali/Android/Sdk`, Flutter/Dart/ADB correct.
     - Interactive Bash (`bash -i -c`): `ANDROID_HOME=/home/kali/Android/Sdk`, Flutter/Dart/ADB correct.
     - Non-interactive Bash spawned from Zsh / Desktop session: `ANDROID_HOME=/home/kali/Android/Sdk`, Flutter/Dart/ADB correct.
     - Verified zero PATH duplication in interactive shells.
     - Preserved Antigravity and Claude Code functionality without interference.
- **Status**: **PASS**

### Priority 8 — Disk-Space Policy & Cleanup Strategy
- **Finding**: Current free disk space is ~10.60–10.64 GiB. A disciplined storage policy is required for Phase 0.
- **Inspected Cache and Build Sizes**:
  - Probe build directory: `2.1 GiB` (`~/zc/phase0/spikes/toolchain-probe/build`)
    - `build/app/intermediates`: 1.7 GiB
    - `build/app/outputs`: 302 MiB (includes `app-debug.apk` 151M)
  - Gradle caches: `3.6 GiB` (`~/.gradle`)
    - `~/.gradle/caches`: 2.8 GiB
    - `~/.gradle/wrapper/dists`: 788 MiB
- **No-Deletion Compliance**: No files or caches were deleted during this pass.
- **Recommended Cleanup Policy (Awaiting Explicit User Approval)**:
  - Once Claude Code re-verifies P0-02, execute `flutter clean` inside `~/zc/phase0/spikes/toolchain-probe`.
  - This safely reclaims **~2.1 GiB**, raising available free space to **~12.7 GiB**.
  - Retain `~/.gradle` wrapper and dependency caches to avoid redundant internet downloads during subsequent builds.
- **Recommended Disk Space Floor for Subsequent Phase 0 Tasks**:
  - **Hard Floor**: 10.0 GiB (stop and warn if free space drops below 10.0 GiB).
  - **Recommended Operational Floor**: 12.0 GiB (achievable by cleaning probe build intermediates).
- **Status**: **PASS**

---

## 3. Preserved Historical Evidence vs. Corrective Artifacts

| Original Historical File | Preservation Path | Corrective Replacement / Accompanying File |
| :--- | :--- | :--- |
| `flutter_download_sha256.txt` | `flutter_download_sha256.original.txt` | `flutter_download_sha256.txt` (corrected UTC timestamps, URLs) |
| `cmdline_tools_download_sha256.txt` | `cmdline_tools_download_sha256.original.txt` | `cmdline_tools_download_sha256.txt` & `cmdline_tools_sha256.txt` |
| `sdkmanager_list_installed.txt` | `sdkmanager_list_installed.original.txt` | `sdkmanager_list_installed.txt` (refreshed with NDK 28) |
| `disk_space.txt` | `disk_space.original.txt` | `disk_space.txt` (corrected unrounded breakdown) |
| `probe_project_inspect.txt` | `probe_project_inspect.original.txt` | `probe_project_inspect.txt` (dependencies & NDK details) |
| `flutter_build_debug.txt` | Preserved untouched (755 KB) | `build_evidence_summary.md` (clean accompanying summary) |
| *N/A (New)* | *N/A* | `telemetry_verification.txt` (disable & config verification) |
| *N/A (New)* | *N/A* | `corrections.md` (this audit response log) |

