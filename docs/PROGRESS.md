# Zinc Cast — Progress (overwrite in place; ≤ 60 lines)

**Updated:** 2026-12-29 · Claude Code (**new look on every screen, on top of the speed, remote and items 1 to 4 work**)
**Work branch:** `claude/flagship-redesign-ahfdo3`, from `claude/project-thread-w795rx` @ `e28d75a`, with
`claude/fast-playback-and-sync-1f4ndx`, `claude/remote-subtitles-audio-125ds8` and `claude/project-thread-k8vk46` joined. `main` is unchanged; no pull request, no merge.
**Next owner action:** try it on a real phone and TV; then DL-35, the release key and the merge.

## Current state
- All six destinations implemented. Radio cancelled. AirPlay unsupported on Android.
- Register: `docs/DEFECTS_AND_LIMITATIONS.md` · matrix: `docs/REQUIREMENTS_TRACEABILITY.md` · changes: `docs/CHANGELOG.md`.
- Builds: `scripts/build-app.sh` (optimized for the owner's phone, from nothing, FFmpeg included, tried on a fresh Kali container). Release compiles unsigned in CI.
- Bindings: regenerated on 2026-12-29 with the owner's yes, twice: the first result didn't build (ADR-0005).

## Done on this branch
| Work | Status |
|---|---|
| New look: glass with a plain fallback, round menu and remote, tap to play with Undo, one search, series, Live TV on favourites | Host-tested, Emulator-verified (Android 15 and 11, pictures of every screen); device- and TV-pending |
| TV remote answers at once; the TV's own changes show within about a second; quick skips add up | Host-tested, measured with a scripted LG; TV-pending |
| Website videos load ahead of the TV, short pauses of the site don't stop it, a paused TV keeps its place | Host-tested, measured; TV-pending |
| Casting with other apps, screen off, on battery or charging, app swiped away (`AwakeForTv`, `TvAlone`) | Implemented, built. A film of 11 minutes sent to a pretend TV, old and new app side by side on emulators (`background.yml`): no stop with a heavy app in front, screen off, Doze, battery saver, rarely used, charger in, little memory and the app swiped away (both apps, Android 15 and 11); only the new app went on after a Wi-Fi drop, had working notification buttons after the swipe, and began the next episode by itself. An emulator does not sleep like a phone, so what the wake locks are worth is not shown |
| Preview pictures and skips in the phone player (`PictureStrip`, `NEARBY`) | Implemented, built, tested on emulators; timed against the old app on one emulator, three rounds (`speed.yml`): first picture after a skip about 0.9 s in a phone film and a website file (old 2.3 to 4.7 s), 1.7 to 1.9 s in a website stream (old 2.2 to 2.8 s); preview beside the finger by 2.0 s from the second drag on (old 16 s), by 10 s on the first drag (old 14 s) (run 52583138517) |
| Music bar only while music plays; a waiting song on the Music screen (`MusicBarRule`) | Implemented, built, tested (`MusicBarRuleTest`; `MusicBarTest` on Android 15) |
| Subtitles and sound of a phone film changed from the TV remote (ADR-0006) | Host-tested, Emulator-verified with a scripted LG; TV-pending |
| One memory of place, sound and subtitles for phone and TV; "Resume" or "Start over" | Host-tested, Emulator-verified; device- and TV-pending |
| Subtitle files on a DLNA TV (2026-12-29) | Host-tested and Emulator-verified with scripted TVs; TV-pending |
| Warning and conversion for DTS and TrueHD films on a DLNA TV (ADR-0005) | Emulator-verified (picture, pitch, subtitles of what the scripted TV got); device- and TV-pending |
| Language and quality of a website video on a DLNA TV | Host-tested, sheet Emulator-verified; TV-pending |
| Folder plays through, watched line, hold for 2x, louder than full | Host-tested, hold Emulator-verified; device-pending |
| Search on OpenSubtitles with the person's own key (ADR-0004) | Emulator-verified with scripted answers; the real service was never asked |
| Own sound decoders: AC-3, E-AC-3, TrueHD, DTS, MP2, ALAC (ADR-0003) | Emulator-verified (pitch measured); device-pending |
| http streams in the phone player only (ADR-0003) | Emulator-verified; device-pending |
| Silent streams with half a codec list, broadcasts without clean restart pictures, reasons for not playing | Emulator-verified; device-pending |
| Ad blocking, switch in Settings, per site (ADR-0003) | Emulator-verified with test lists, host-tested with the real lists; device-pending |
| TV guide: now and next | Host-tested, row Emulator-verified; no real guide server tried |
| Backup: save and restore | Round trip Emulator-verified; the system's file screen is device-pending |
| Website videos on a DLNA TV: length, skipping, resume, fMP4, separate sound, open AES-128 | Host-tested with a scripted TV, output compared with ffmpeg; TV-pending |
| Phone files told by what they are, under the TV's own name for the type | Host-tested; TV-pending |
| Preview picture while dragging the time bar | Emulator-verified; device-pending |
| Remembered TV, reconnecting, volume buttons, next item and sleep timer on the TV | Host-tested, remote's screen Emulator-verified; TV-pending |
| "Open with" for videos of other apps (2026-12-29, branch `claude/open-videos-from-other-apps-79rqyr`) | Emulator-verified (Android 15 and 11, a separate test app); device- and TV-pending, Telegram itself not tried |
| Share menu, Chromecast check, a page's subtitles | Host-tested, sheet Emulator-verified; device- and TV-pending |
| Everything of `claude/project-thread-x6fs4g` (Back, player edges, seek interval, remote, GENA) | as before: Emulator-verified or host-tested; device- and TV-pending |

## Last verified run (GitHub Actions, ubuntu-24.04, JDK 21, Rust 1.100.0)
Run 52608367619, `a3564b4`, the app as it is (after it only documents, test scripts and the picture's height on phones below 580 dp changed): all 17 jobs passed.
Rust 361 passed, 13 ignored · Android unit tests 960, 0 failed, 2 skipped · lint 0 errors · unsigned release build succeeds.
Emulator tests: TV remote, opening from another app and player edges on Android 15 and 11; resume, formats and converted TV sound,
screens and sheets, player, Browser, ad blocking, own-phone build on Android 15.
Old look against new on one emulator without a graphics chip (run 52595008857): start and Home as fast; scrolling 89 to 97 ms for half of the
frames, 150 ms for nine in ten in both; new videos' pictures 2.1 to 0.8 s of processor time.
Repeated four times each: background sound (52593976515, 4 of 4), player edges with three buttons (52593971925, 3 of 4: DL-40).
`kali-build.yml`, run 52546805433 (`a5efa05`): `scripts/build-app.sh` on a fresh Kali.
DL-40 (a paused video stays black, rarely) is not fixed; see the register.
Playlist sample: 339 of 431 channels played in the app (reliability doc §7.1).

## Still open
1. A real phone, a real Chromecast, a real DLNA TV: nothing on this branch was tried on one.
2. A sample of the owner's playlist was opened from a server in the USA (reliability doc §7.1); from India the country limits differ.
3. FFmpeg's video decoders are a new question for the owner: MPEG-2 pictures are about 1 % of the channels, 10-bit H.264 none of the sample.
4. DL-07, DL-08, DL-16, DL-21, DL-26, DL-32, DL-35, LIM-10, LIM-15, LIM-41, LIM-48 to LIM-60, DL-40: see the register.

## Working rules that changed
- Checks run in `.github/workflows/checks.yml` on every push to `claude/**`: Rust, unit tests, lint, emulator tests,
  unsigned release build. `kali-build.yml` tries the build script on a fresh Kali. Both are read-only, without secrets.
- An emulator that crashes is restarted for the tests that had not finished; a failed test is never run again.

## Owner decisions (recorded in 13_PHASE1_DECISION_RECORD.md)
- **D-12 Option A:** Music = READ_MEDIA_AUDIO; Photos = Photo Picker only (no READ_MEDIA_IMAGES).
- **D-13:** Chromecast via the official Cast Sender SDK; AirPlay unsupported; Fire TV via DLNA receiver apps only.
- Still open: D-11 production keystore and device/TV testing; D-9 legal inputs (final text only); DL-35 removal.
