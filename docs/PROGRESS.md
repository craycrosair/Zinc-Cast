# Zinc Cast — Progress (overwrite in place; ≤ 60 lines)

**Updated:** 2026-12-23 · Claude Code (**formats, sound, http streams, ad blocking, TV guide and backup built on a work branch**)
**Work branch:** `claude/more-formats-0ehc34`, from `claude/project-thread-x6fs4g` @ `f088a3e`. `main` is unchanged; no pull request, no merge.
A second branch, `claude/project-thread-caa60b`, holds the TV relay, remote and seek preview; the two are joined for one build.
**Next owner action:** try the joined build on a real phone with their own playlist and films; then DL-35, the release key and the merge.

## Current state
- All six destinations implemented. Radio cancelled. AirPlay unsupported on Android.
- Register: `docs/DEFECTS_AND_LIMITATIONS.md` · matrix: `docs/REQUIREMENTS_TRACEABILITY.md` · changes: `docs/CHANGELOG.md`.
- Builds: `scripts/build-app.sh` (optimized for the owner's phone, from nothing, FFmpeg included, tried on a fresh Kali container). Release compiles unsigned in CI.
- Bindings: regenerated once on this branch (`4bb8037`, only additions), with the owner's yes of 2026-12-23.

## Done on this branch
| Work | Status |
|---|---|
| Own sound decoders: AC-3, E-AC-3, TrueHD, DTS, MP2, ALAC (ADR-0003) | Emulator-verified (pitch measured); device-pending |
| http streams in the phone player only (ADR-0003) | Emulator-verified; device-pending |
| Silent streams with half a codec list, broadcasts without clean restart pictures, reasons for not playing | Emulator-verified; device-pending |
| Ad blocking, switch in Settings, per site (ADR-0003) | Emulator-verified with test lists, host-tested with the real lists; device-pending |
| TV guide: now and next | Host-tested, row Emulator-verified; no real guide server tried |
| Backup: save and restore | Round trip Emulator-verified; the system's file screen is device-pending |
| Everything of `claude/project-thread-x6fs4g` (Back, player edges, seek interval, remote, GENA) | as before: Emulator-verified or host-tested; device- and TV-pending |

## Last verified run (GitHub Actions, ubuntu-24.04, JDK 21, Rust 1.100.0)
Run 51279296123, `1ed18fc` (only documents and temporary checks changed after it):
Rust 288 passed, 7 ignored · Android unit tests 815, 0 failed, 2 skipped · lint 0 errors, 175 warnings · unsigned release build succeeds.
Emulator tests: formats 15, ad blocking 5, screens 7, player 15, Browser 21, player edges 4 on Android 11: all passed. Player edges on
Android 15: 3 of 4 passed; a paused video stayed black (DL-40 of `claude/project-thread-caa60b`, seen there without this branch's changes).
Opened and paused 361 times on the emulator, 3 stayed black although the player had drawn pictures; 2 of these came back on play.
Playlist sample: 339 of 431 channels played in the app (reliability doc §7.1).

## Still open
1. A real phone, a real Chromecast, a real DLNA TV: nothing on this branch was tried on one.
2. A sample of the owner's playlist was opened from a server in the USA (reliability doc §7.1); from India the country limits differ.
3. FFmpeg's video decoders are a new question for the owner: MPEG-2 pictures are about 1 % of the channels, 10-bit H.264 none of the sample.
4. DL-07, DL-08, DL-16, DL-21, DL-26, DL-32, DL-35, LIM-10, LIM-15, LIM-41, LIM-48 to LIM-50: see the register.

## Working rules that changed
- Checks run in `.github/workflows/checks.yml` on every push to `claude/**`: Rust, unit tests, lint, emulator tests,
  unsigned release build. `kali-build.yml` tries the build script on a fresh Kali. Both are read-only, without secrets.
- An emulator that crashes is restarted for the tests that had not finished; a failed test is never run again.

## Owner decisions (recorded in 13_PHASE1_DECISION_RECORD.md)
- **D-12 Option A:** Music = READ_MEDIA_AUDIO; Photos = Photo Picker only (no READ_MEDIA_IMAGES).
- **D-13:** Chromecast via the official Cast Sender SDK; AirPlay unsupported; Fire TV via DLNA receiver apps only.
- Still open: D-11 production keystore and device/TV testing; D-9 legal inputs (final text only); DL-35 removal.
