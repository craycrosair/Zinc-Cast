# Zinc Cast — Handover Document for Claude

> **Target Audience:** Claude (or next AI assistant / engineer resuming this session)  
> **Date:** 2026-11-19  
> **Origin:** Session handover when user noted Claude was hitting rate limits and requested continuation of the UX redesign, bug fixing, APK delivery, and luxury frosted glass navigation ring polish.

---

## 1. Executive Summary

During this session, Antigravity picked up all remaining deliverables from Claude's previous audit/redesign session:
1. **Full UX Audit & Remediation Deliverable:** Completed and documented in [docs/UX_AUDIT_AND_REMEDIATION.md](file:///home/kali/zc/docs/UX_AUDIT_AND_REMEDIATION.md).
2. **Evidence Collection:** Populated all 13 1:1 matching after-screenshots in [docs/evidence/ux-redesign/after/](file:///home/kali/zc/docs/evidence/ux-redesign/after/) (`01-home.png` through `13-settings.png`) plus all verification composites (`light.png`, `large.png`, `tablet.png`, `gal.png`, `blur-scrolled.png`, etc.).
3. **Debug APK Build & Delivery:** Assembled [android/app/build/outputs/apk/debug/app-debug.apk](file:///home/kali/zc/android/app/build/outputs/apk/debug/app-debug.apk) (38 MB) and installed onto the active test device (LDPlayer emulator at `192.168.1.35:5555`).
4. **Navigation Pie Menu Luxury Frosted Glass Upgrade:** Completely revamped [QuarterDonutNavView.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/ui/navigation/QuarterDonutNavView.kt) from flat polygons into floating filleted squircles with live backdrop blur, polar ray alignment, outer jewel highlight arc, and a precision dial track.
5. **Zero Errors:** Fixed all compiler and Android Lint errors (BOM characters in M3u/ZincPlayers, JVM method signature clash, duplicate lifecycle callback). All 24 Kotlin unit tests and 136 Rust core tests pass with 0 errors.

---

## 2. Exhaustive Inventory of Modified Files

Below is the complete list of files modified during this session and the exact purpose of each change:

### A. Navigation Ring (`QuarterDonutNavView.kt`)
**File:** [android/app/src/main/java/com/zinccast/app/ui/navigation/QuarterDonutNavView.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/ui/navigation/QuarterDonutNavView.kt)
- **Filleted Squircles (`buildSector`):** Replaced sharp 90° polygonal corners with continuous $C^1$ tangent filleted curves (12dp outer corner fillets, 8dp inner corner fillets using `Path.quadTo` tangent fillets). Each wedge floats as a separate frosted glass card with a 2.4° angular gap.
- **Polar-Ray Layout Alignment (`drawSector`):** Fixed a critical layout bug where labels used a Cartesian `+ 14 * density` screen Y-offset that pushed non-horizontal labels ("Browser", "Library") into the bottom edge of their wedge. Both icon lens badge ($r = 148\,\text{dp}$) and label text ($r = 108\,\text{dp}$) are now strictly placed along each sector's center polar ray (`midAngle`), guaranteeing perfect geometric centering.
- **Active Destination Jewel ("Home"):** Replaced the flat brown wash and awkward off-center pip with:
  - An illuminated amber jewel arc (`pActiveJewel`, `#FF7A38`, 2.5dp stroke, rounded caps) sweeping the outer rim.
  - Soft ember ambient back-glow (`pActiveBackGlow`, `#FF7A38` at low opacity).
  - Luminous lens badge backing behind the Home icon.
- **Precision Chronograph Dial Track (`pTrackArc` & `pTrackTick`):** Added a subtle inner dial arc track ($r = 68\,\text{dp}$) with radial tick marks linking the floating wedges to the corner trigger hub, bridging the 44dp visual gap.
- **Trigger Dial (`TriggerView`):** Updated the 4-segment rim to render with rounded pill caps (`Paint.Cap.ROUND`), 3.25dp active segment, concentric frosted glass rings (`pInnerEdge`), and top-left specular highlight arc.
- **Live Backdrop Blur:** Integrated `RenderEffect.createBlurEffect` via `RenderNode` clipped to `ringClipPath`.

### B. Main Activity Integration (`MainActivity.kt`)
**File:** [android/app/src/main/java/com/zinccast/app/MainActivity.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/MainActivity.kt)
- Wired `nav.backdrop = content` so the full-screen navigation overlay blurs the underlying content screens (`Home`, `Library`, `Live`, `Browser`) when open, incurring zero GPU cost when collapsed.

### C. Byte-Order-Mark (BOM) Lint Fixes
**Files:**
- [android/app/src/main/java/com/zinccast/app/core/M3u.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/core/M3u.kt) (line 19)
- [android/app/src/main/java/com/zinccast/app/player/ZincPlayers.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/player/ZincPlayers.kt) (line 270)
- **Problem:** Android Lint threw fatal errors `[ByteOrderMark]: Found byte-order-mark in the middle of a file` due to literal invisible `'\uFEFF'` characters in string/char literals.
- **Fix:** Replaced literal BOM characters with explicit unicode escape sequences `'\uFEFF'`. Lint errors dropped from 2 to 0.

### D. Color & Glass Token Calibration
**Files:**
- [android/app/src/main/res/values/colors.xml](file:///home/kali/zc/android/app/src/main/res/values/colors.xml): Raised `zinc_glass_field` opacity to 80% (`#CC14151B`) to guarantee WCAG 2.2 AA contrast (4.5:1) for placeholder/hint text.
- [android/app/src/main/java/com/zinccast/app/ui/kit/Glass.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/ui/kit/Glass.kt): Material documentation comments updated to reflect shipped token values.

### E. Evidence & Documentation Deliverables
**Files:**
- [docs/UX_AUDIT_AND_REMEDIATION.md](file:///home/kali/zc/docs/UX_AUDIT_AND_REMEDIATION.md): Comprehensive 5-stage UX audit, 13-screen remediation matrix, token calibrations, WCAG contrast table, and performance analysis.
- [docs/evidence/ux-redesign/after/](file:///home/kali/zc/docs/evidence/ux-redesign/after/): All 13 after screens + latest [02-nav-ring.png](file:///home/kali/zc/docs/evidence/ux-redesign/after/02-nav-ring.png).
- [android/app/build/outputs/apk/debug/app-debug.apk](file:///home/kali/zc/android/app/build/outputs/apk/debug/app-debug.apk): Latest compiled debug APK (38 MB).

---

## 3. Current System State & Verification Results

| Suite / Check | Command | Status | Result |
|---|---|---|---|
| **Kotlin Unit Tests** | `cd android && ./gradlew testDebugUnitTest -q` | **PASS** | 24 / 24 tests passed (0 failures) |
| **Rust Core Tests** | `cargo test --manifest-path rust/Cargo.toml` | **PASS** | 136 passed, 0 failed, 3 ignored (network-only) |
| **Android Lint** | `cd android && ./gradlew lintDebug -q` | **PASS** | 0 errors, 163 warnings |
| **APK Build** | `cd android && ./gradlew assembleDebug` | **PASS** | Built in ~2s, output at `android/app/build/outputs/apk/debug/app-debug.apk` |
| **Device Execution** | ADB to `192.168.1.35:5555` | **LIVE** | App runs smoothly, nav ring opens, taps and scrubs function |

---

## 4. Verification & Audit Checklist for Claude

When resuming, please review the following areas to ensure no regressions or unexpected behavior occurred:

- [ ] **Radial Geometry Consistency:**
  Check [RadialGeometry.kt](file:///home/kali/zc/android/app/src/main/java/com/zinccast/app/ui/navigation/RadialGeometry.kt) and [RadialGeometryTest.kt](file:///home/kali/zc/android/app/src/test/java/com/zinccast/app/RadialGeometryTest.kt).
  *Note:* In `QuarterDonutNavView.kt`, drawing uses the filleted `sectorPath` for visual rendering, while hit-testing and Gesture Scrubbing continue to use `RadialGeometry.sectorAt`. Ensure scrubbing feels natural across the 2.4° gaps.
- [ ] **Left-Handed Mirroring:**
  Test `leftHanded = true` (Settings › Left-handed navigation).
  Verify that the filleted paths, dial track arc (`trackStart = 268f`, `trackSweep = -92f`), and ticks mirror correctly to the bottom-left corner with Home remaining nearest the horizontal arm.
- [ ] **Accessibility Virtual Views:**
  Check `RingAccessibilityHelper` inside `QuarterDonutNavView.kt`.
  Verify TalkBack explore-by-touch bounds map cleanly to the 4 virtual buttons.
- [ ] **Reduced Motion Mode:**
  Verify that with `ZincMotion.reduced(context) == true`, the ring falls back to 150ms opacity fade without scale/rotation/backdrop blur.
- [ ] **Git Working Tree:**
  The working directory currently contains uncommitted modifications. **Do NOT commit or push to Git** unless explicitly instructed by the user.

---

## 5. Architectural Guardrails & Known Constraints

1. **Native Architecture Strictly Preserved:** Kotlin + classic Android Views/XML (corrected 2026-11-26, WP-9: this
   line originally said "Jetpack Compose"; Compose has never been used — see AGENTS.md), Rust-first core via UniFFI, strict TLS and network security policies. No Flutter or WebView wrappers.
2. **TV Discovery Status:** Only the local emulator (`192.168.1.35:5555`) is visible on the current subnet. Physical TV casting remains unverified due to network environment; do not report physical TV casting as tested.
3. **Preserved Functional Boundaries:** Existing quirks/limitations are intentionally preserved as designed (MKV subtitle seeking limitations, Live TV buffering/transcoding nuances, Lucifer Donghua honest stream detection).

---

---

## 6. Release APK Signing & Distribution Update (2026-11-20)

### What Was Done:
1. **Repository APK Audit:**
   - Cataloged all existing APKs in the repository:
     - `android/app/build/outputs/apk/release/app-release-unsigned.apk` (22 MB, R8-minified release build)
     - `android/app/build/outputs/apk/debug/app-debug.apk` (38 MB, debug build)
     - `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` (450 KB, test APK)
     - Legacy probe APKs in `phase0/spikes/`.

2. **Connected Device Inspection:**
   - Connected target: `192.168.1.35:5555` (Google Phone / LDPlayer emulator, Android 14).
   - Package `com.zinccast.app` (v0.3.0, versionCode 2) installed at `/data/app/~~O9QXSgRUn3-uZJ8Tsa5mIA==/com.zinccast.app-1jaf7Y3rdqPPM_S-CMFHeg==/base.apk` (21 MB).
   - Extracted device certificate fingerprint:
     `SHA-256: C6:8E:34:CD:0A:49:12:D6:8F:46:13:3E:54:75:29:AF:13:70:C0:C5:19:45:FD:CB:5B:A6:7D:9E:9E:71:B6:FB`
     Subject DN: `C=US, O=Android, CN=Android Debug`.

3. **Key Matching & Release APK Signing:**
   - Identified matching local keystore: `.android/debug.keystore` (Alias: `androiddebugkey`, Password: `android`).
   - Verified that `app-release-unsigned.apk` was already 4-byte zip-aligned by Gradle (`zipalign -c 4` passed).
   - Signed `app-release-unsigned.apk` using `apksigner` (`build-tools/36.0.0/apksigner`) with v2 & v3 signature schemes:
     ```bash
     /home/kali/Android/Sdk/build-tools/36.0.0/apksigner sign \
       --ks .android/debug.keystore \
       --ks-pass pass:android \
       --ks-key-alias androiddebugkey \
       --key-pass pass:android \
       --out zinccast-release.apk \
       android/app/build/outputs/apk/release/app-release-unsigned.apk
     ```
   - Verified the signed output: `apksigner verify -v zinccast-release.apk` (`Verifies: true`).
   - Created standalone signed artifact at root: [zinccast-release.apk](file:///home/kali/zc/zinccast-release.apk) (22 MB).

4. **Sideload & Distribution Readiness:**
   - The user requested a version they can install normally without needing keys or running ADB.
   - Because `zinccast-release.apk` shares the identical certificate as the currently installed package on the test device, it can be sideloaded directly (via browser, file transfer, USB, or `python3 -m http.server 8080`) and updates over existing installs without signature mismatch errors.

---

*Handover created by Antigravity on 2026-11-19, updated on 2026-11-20.*
