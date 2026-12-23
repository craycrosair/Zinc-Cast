# Zinc Cast — Progress (overwrite in place; ≤ 60 lines)

**Updated:** 2026-12-23 · Claude Code (**master brief: Batches B2, 4, 5, 6 and the bug hunt done on the work branch**)
**Work branch:** `claude/project-thread-x6fs4g`, from `main` @ `6f1c68e`. `main` is unchanged; no pull request, no merge.
**Next owner action:** try the app on a real phone, a Chromecast and a DLNA TV; then DL-35, the release key and the merge.

## Current state
- All six destinations implemented. Radio cancelled. AirPlay unsupported on Android.
- Register: `docs/DEFECTS_AND_LIMITATIONS.md` · matrix: `docs/REQUIREMENTS_TRACEABILITY.md` · changes: `docs/CHANGELOG.md`.
- Builds: `scripts/build-app.sh` (optimized for the owner's phone, from nothing, tried on a fresh Kali container). Release compiles unsigned in CI.
- The old debug signing key is gone with the old machine: a build from a new machine can't update an installed debug app;
  that one has to be uninstalled first, which deletes its data. Production signing is undecided (D-11).

## Done on this branch
| Work | Status |
|---|---|
| Browser Back (P1) | Emulator-verified; device-pending |
| Player edge to edge (black strip along the bottom) | Emulator-verified on Android 11 and 15 with screenshots; device-pending |
| Double-tap seek interval, single buffering ring | Emulator-verified; device-pending |
| Stage B2 player audit | five defects fixed; Host-tested, background sound Emulator-verified; device-pending |
| Batch 4 Chromecast remote | Host-tested with fakes; TV-pending |
| Batch 5 GENA, polling, mute, subtitles (Rust) | Host-tested with a scripted TV; TV-pending |
| Batch 5 bindings | regenerated with the owner's yes (2026-12-22), only additions |
| Batch 6: TV volume and mute in the remote, subtitle files on a Chromecast | Host-tested through the real library; TV-pending |
| DL-01, 02, 25, 33, 34, 37, 38, 39, banner, flaky filter test | closed; evidence in the register |

## Last verified run (GitHub Actions, ubuntu-24.04, JDK 21, Rust 1.100.0)
Commit 73f1942, run 51228753944 (only docs changed after it):
- `cargo test --workspace --locked`: 271 passed, 0 failed, 7 ignored. `cargo fmt --check` and `cargo clippy -D warnings`: clean.
- `testDebugUnitTest`: 773 tests, 0 failures, 2 skipped. `lintDebug`: 0 errors, 172 warnings (170 at the start).
- Emulator, Android 15, gesture navigation: BrowserBackTest 21/21, PlayerUxTest 15/15, ScreensTest 5/5.
- Emulator, Android 11 and 15, gesture and three-button navigation, with and without a cutout: PlayerEdgeTest 4/4 each.
- `assembleRelease`, unsigned, R8, 4 ABIs: builds, not run.

## Still open
1. A real phone, a real Chromecast, a real DLNA TV: nothing on this branch was tried on one.
2. DL-07 retry tuning, DL-08 share lifetime (accepted), DL-16 (by design), DL-21 (monitor), DL-26 and DL-32 (need a TV),
   DL-35 (owner decision, with the next regeneration).
3. TalkBack speech, Switch Access, hardware keyboard (LIM-15, LIM-41).
4. A signed release build has never been installed or run (LIM-10).

## Working rules that changed
- Checks run in `.github/workflows/checks.yml` on every push to `claude/**`: Rust, unit tests, lint, emulator tests,
  unsigned release build. `kali-build.yml` tries the build script on a fresh Kali. Both are read-only, without secrets.
- An emulator that crashes is restarted for the tests that had not finished; a failed test is never run again.

## Owner decisions (recorded in 13_PHASE1_DECISION_RECORD.md)
- **D-12 Option A:** Music = READ_MEDIA_AUDIO; Photos = Photo Picker only (no READ_MEDIA_IMAGES).
- **D-13:** Chromecast via the official Cast Sender SDK; AirPlay unsupported; Fire TV via DLNA receiver apps only.
- Still open: D-11 production keystore and device/TV testing; D-9 legal inputs (final text only); DL-35 removal.
