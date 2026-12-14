# LDPlayer Round 3 — UX batch visual verification and corrections (2026-12-03)

**Evidence level: EMULATOR** (LDPlayer, Android 14 / API 34, x86_64 with libhoudini ARM translation, 720×1280 @ 320 dpi).
No physical device, no TV, no casting to the LG TV (listed in pickers, never tapped). Debug signing identity only.
Evidence: selected screenshots in `docs/evidence/2026-12-03-ldplayer-r3/`; the full set (incl. video, frame samples, gate outputs) stays in `~/ZincCast-Setup/tasks/ldplayer-r3*/`.

## 1. Device identification (before every install)
192.168.1.36:5555 is identified as LDPlayer by `/system/bin/ldinit`, `/system/bin/ldmountsf`, `com.ldmnq.launcher3`, and
`ro.dalvik.vm.native.bridge=libhoudini.so`. `release-debug.sh` re-checks the native bridge and `ldinit` before installing
(`device-id.txt`).

## 2. Builds (ledger `android/version-history.txt`; no versionCode reused)
| Code | Name | Task | APK SHA-256 | Purpose |
|---|---|---|---|---|
| 40003 | 0.4.0-alpha.3 | ldplayer-r3 | 41c89c00…d9abb7 | UX batch, first install (findings D1–D8) |
| 40004 | 0.4.0-alpha.4 | ldplayer-r3b | 6e3a856e…841aa3 | R3 corrections D3–D8 (agy runs r3fix-d/a/b/c) |
| 40005 | 0.4.0-alpha.5 | ldplayer-r3c | 3bcbd45c…b39324 | Compact header: ignore idle re-layout, pull-down, TalkBack (r3fix-e) |
| 40006 | 0.4.0-alpha.6 | ldplayer-r3d | 697729be…de6dbb | Photos landscape: cap bottom padding so the list lays out (r3fix-f) |
| 40007 | 0.4.0-alpha.7 | ldplayer-r3e | 017e5b93…6d5bc4 | Drag-up collapses a list that cannot scroll (r3fix-g) |
| 40008 | 0.4.0-alpha.8 | ldplayer-r3f | e8a71e2c…76076f | Gesture in screen coordinates (r3fix-h) |
| 40009 | 0.4.0-alpha.9 | ldplayer-r3g | bcf3f04f…24c20d | Diagnostic build: temporary debug-only touch logs (r3fix-i) |
| **40010** | **0.4.0-alpha.10** | **ldplayer-r3h** | **4861d9b2…ccbc15** | **Final: one header change per gesture; diagnostics removed (r3fix-j)** |

Gates, every build (all PASS):
- `aapt2 dump badging`: `com.zinccast.app.debug`, the expected versionCode and name, and ABIs arm64-v8a, armeabi-v7a, x86, x86_64.
- `apksigner verify`: v2, cert SHA-256 `0dd844b0…3cd467`, which is the dedicated debug key.
- `zipalign -c -P 16`: PASS.
- All 4 `libzinc_ffi.so` are byte-identical to the llvm-strip'd approved P-2d libraries (`verify_native.py`).
- 64-bit LOAD alignment 0x4000.
- No READ_MEDIA_IMAGES.

Production signing was never used or created.

## 3. Host verification (final source, alpha.10)
`testDebugUnitTest`: exit 0, 74 suites, **616 tests, 0 failures, 0 errors, 2 skipped**. `lintDebug`: exit 0,
**0 errors**, 150 warnings (style only; 147 before R3 plus 3 from the new code), 1 hint. Run through the guarded Gradle wrapper with JDK 21.
Every correction passed `zc scope-check`.

## 4. Results by area
| Area | Result | Evidence |
|---|---|---|
| Compact two-tier donut: 6 destinations (2 inner + 4 outer), every sector ≥ 84×84 dp (≥ 48 dp), labels unclipped | PASS | `p02-donut.png`, `r01-donut-open-check.png` |
| Narrow 320 dp (640×1280): donut, Browser bar, Music sheet fit | PASS | `n02/n04-donut-320dp.png`, `n05-browser-320dp.png`, `n06-music-sheet-320dp.png` |
| Short portrait 320×569 dp: donut (not rail), fits | PASS (D7 fixed) | `r03-portrait-569dp.png`, `r04-donut-569dp.png` |
| Landscape rail: 6 items 72×48 dp; Live TV and Home scroll as pages | PASS | `l04-home-landscape.png`, `l08-live-landscape.png` |
| Landscape compact header: Music, Videos, Photos collapse on drag up and expand on pull down, repeatably; taps still open items | PASS (D6 fixed, alpha.10) | `r20-*-collapsed-a10.png`, `r21-*-expanded-a10.png`, `r-landscape-a10.png` |
| Portrait unchanged (header stays; compact rules off at ≥ 480 dp tall) | PASS | `r22-music-portrait-a10.png`, `r23-photos-portrait-a10.png` |
| Browser bar at the top | PASS | `p03-browser-newtab.png`, `r24-browser-portrait-a10.png` |
| Chrome hide and show smooth (sampled frames, no 72 dp jump) | PASS | `frames-show/sheet.png`, `v01-hide.mp4` |
| Wi-Fi banner below the Browser bar and following hide/show; never over the Home logo or Settings | PASS (D3 fixed) | `p08-browser-banner-sheet.png`, `r06-banner-sheet.png` |
| Browser page menu regrouped; disabled Forward focusable | PASS | `p09-page-menu.png` |
| History by day, Clear history right-aligned, confirmation, empty state survives force-stop | PASS (success path) | `p10`–`p12` |
| Music: Cast to TV primary, Play on this phone explicit | PASS | `p14-music-track-sheet.png`, `p17-music-sheet-phone.png` |
| Music picker says "Listen here instead of on a TV"; choosing it plays in the Music player (not the video player) | PASS (D4/D5 fixed) | `r02-picker-listen-here.png` + dumpsys media_session PLAYING |
| Videos: sheet, local MP4 playback in PlayerActivity, queue sheet (single item: up/down disabled but focusable) | PASS | `p24`–`p27` |
| Photos TV-first: Cast slideshow primary, Phone slideshow explicit; sheet Cast to TV / View on this phone / Slideshow on this phone; pickers show media line, no phone row; viewer opens | PASS | `p19`–`p23` |
| Device selection: picker opens without casting; LG TV listed, not tapped | PASS (no cast performed) | `p15-device-picker-music.png` |
| Donut open hides background from accessibility (compressed dump: 6 sectors + trigger only) | PASS (D8 fixed) | `r01-donut-a11y.png` |
| TalkBack speech and disabled-control announcements | **Not testable**: TalkBack is not installed on LDPlayer (installing it needs an unapproved download). Structural evidence only: disabled tiles are focusable with descriptions. | uiautomator dumps |

## 5. Findings and fixes
| ID | Sev | Finding (alpha.3) | Fix | Status |
|---|---|---|---|---|
| D1 | S3 | Floating trigger, mini player and Dock overlap the last row at rest | none: the list scrolls clear by design (bottom padding) | Open, by design; see residual R-1 |
| D2 | — | Wi-Fi banner did not appear with `svc wifi disable` | none: LDPlayer keeps the network agent up; airplane mode shows the banner | Closed, emulator limitation |
| D3 | S2 | Wi-Fi banner covered the Home logo, Settings and other screens' top actions | banner reserves its space (`bannerSpace()`/`applyTopInsets()`), clears the rail | Fixed (alpha.4) |
| D4 | S3 | Song picker said "Watch here" | `DeviceSheet.phoneSubtitle`, "Listen here instead of on a TV" for audio | Fixed (alpha.4) |
| D5 | S2 | "Play on this phone" in the picker sent a song to the video player | `pendingPhoneAction`, Music's own `playHere` | Fixed (alpha.4) |
| D6 | S2 | Landscape: fixed headers + floating stack left no usable list (Videos, Music, Photos) | `CompactHeader` (< 480 dp tall); Photos padding cap; drag-driven collapse/expand; one change per gesture | Fixed (Music/Videos alpha.4; Photos alpha.10) |
| D7 | S2 | Rail shown in portrait on phones < 600 dp tall | `RailMetrics.useRail` = width ≥ 600 or (landscape and height < 600) | Fixed (alpha.4) |
| D8 | S3 | Background stayed in the accessibility tree with the donut open | NO_HIDE_DESCENDANTS on content, stack and rail while open | Fixed (alpha.4) |

D6 needed four device iterations. The causes were found on the device, not guessed:
1. RecyclerView's idle re-layout after a collapse looked like a scroll (fixed in alpha.5).
2. In landscape the Photos list's bottom padding filled its whole height, so nothing was laid out (alpha.6).
3. A short list cannot scroll, so no scroll event fires (alpha.7).
4. Showing or hiding the header moves the list under the finger, and RecyclerView read that as a drag in the opposite direction, undoing the change. The alpha.9 temporary debug logs proved this, and alpha.10 fixed it.

## 6. Residuals and testing gaps (documented, not fixed)
- **R-1 (S3, D1 family):** in landscape with the header expanded, the mini player overlaps Photos tiles. Photos padding is capped so the list can lay out. One upward drag collapses the header and clears it (`r21-Photos-expanded-a10.png`).
- **Testing gap: pending-cast-action selection.** Choosing a real TV in the picker after a pending photo, slideshow or media action was not exercised: no TV casting was authorised. Covered by review only.
- **Testing gap: Clear History failure path.** `runHistoryClear` restores the previous history on failure. Only the success path was exercised on LDPlayer; no fault injection was available.
- **TalkBack speech:** not verified (not installed). Wi-Fi loss through `svc wifi` cannot be simulated on LDPlayer.
- `CompactHeader` gesture logic (`pullDown`, `gestureDecided`) is device-verified only. The JVM tests cover `decide()`, `isCompact()` and `useRail()`.
- No independent agent review of the r3fix-e…j diffs (CompactHeader.kt, PhotosScreen.kt). They were reviewed by Claude and verified on the device.

## 7. Device state after the round
- Shared test fixtures are kept for the next round: `/sdcard/Music/zc-tone-{1,2,3}.wav`, `/sdcard/Movies/zc-sample.mp4`,
  `/sdcard/Pictures/{ai_1.mp4,zc-photo-{1,2,3}.jpg}`, `/sdcard/Download/zc-test.m3u`.
- This round's temporary media and screen captures were removed (r3-hide.mp4, m1–m3.png, rb1–rb2.png).
- `/sdcard/o.png`, dated 2026-12-03, was left in place because its origin is unconfirmed.
- Display reset (`wm size/density reset`: 720×1280 @ 320). Rotation portrait (user_rotation 0). alpha.10 (40010) is installed.
