# Owner checkpoint: regenerate the UniFFI bindings (Batch 5 → Batch 6)

Status: **done.** The owner said yes on 2026-12-22; the script ran on the work branch and only added declarations. DL-35 was
not decided, so the two old exports stayed. Batch 6 is written (`cast/DlnaRemote.kt`, `cast/CastSubtitles.kt`) and
host-tested. No real TV was used. What follows is the note as it was before that step.

## What changed in the exported surface (`rust/crates/zinc-ffi/src/lib.rs`)

Only additions. Every function, record and enum the current bindings use keeps its signature, so the app builds and runs
with the current bindings (unit tests load the new library through them).

| New export | Signature | Why |
|---|---|---|
| `ZincEngine.set_muted` | `async (muted: bool) -> Result<()>` | Mute a DLNA TV. `InvalidState` if it has no mute control |
| `ZincEngine.muted` | `async () -> Result<bool>` | Read the TV's own mute state |
| `ZincEngine.volume_changes` | `() -> VolumeStream` | The TV's volume or mute changed, whoever changed it |
| `VolumeStream` (object) | `async next() -> RendererVolume?`, `unsubscribe()` | Its own stream: a new `EngineEvent` variant would break the current bindings |
| `RendererVolume` (record) | `volume: u8?` (0–100), `muted: bool?` | `null` = the TV doesn't say |
| `ZincEngine.attach_subtitles` | `(media_url: String, files: Vec<bytes>, offset_ms: i64) -> Result<Vec<String>>` | Serve converted subtitles beside a shared video |

Without a regeneration these already work, because they need no new API: TV events (GENA), polling every 2 s while playing
and 5 s while paused, no polling while nobody listens, and asking only once for an action the TV lacks.

## What you run

On Linux with the pinned toolchain, on a clean checkout of the work branch:

```bash
rust/scripts/gen-bindings.sh
git diff --stat -- android/app/src/generated rust/bindings
```

Expected: `android/app/src/generated/uniffi/com/zinccast/core/zinc_ffi.kt` changes, and `ZincCore.swift` and
`ZincCoreFFI.h` in `rust/bindings/swift/`. All of it additions for the six rows above. A **removed** or changed existing
declaration is a reason to stop. The script deletes and rewrites both output folders. Commit the result by itself.

**Risk:** bindings and native library must come from the same source. New bindings with an older `libzinc_ffi.so` fail at
start (missing function or checksum), so rebuild the app with `scripts/build-app.sh` afterwards.

## Decide at the same time: DL-35

The deprecated exports `share_local_media` and `share_local_media_to(fd: i32)` are still there. Removing them, and
documenting that the caller of `OwnedFile.adopt` gives up the descriptor, both change checksums, so they were left alone.

- **Remove them in this regeneration (suggested):** one regeneration instead of two. The app does not call them.
- **Leave them:** nothing breaks, and a future caller could still close a reused descriptor twice.

## Batch 6 plan, after the regeneration

Nothing below is stubbed or faked in the app today.

1. **Remote, DLNA volume and mute.** `MainActivity` collects `engine.volumeChanges()` while `RemoteSheet` is open
   (`lifecycleScope`, `try/finally { unsubscribe() }`; `next()` returns null after shutdown). Feed it into the same
   `RemoteSessionState` that Chromecast uses. `muted == null` hides the mute button. `setMuted` failing with
   `InvalidState` removes the button without an error; other errors go through `ErrorText.Action.CONTROL`.
2. **Subtitles on a Chromecast.** After `shareFileTo`, call `attachSubtitles(url, files, offsetMs)` on `Dispatchers.IO`
   (it converts up to 4 MB per file) and pass the URLs to `ChromecastMedia` as `text/vtt` tracks. A changed offset calls it
   again and reloads the tracks at the same position. `UnsupportedMedia` means: "This subtitle file can't be read."
3. **Subtitles on a DLNA TV.** There is no common standard, and the core does not advertise the URLs to the TV yet. Show
   "This TV can't show subtitle files from Zinc Cast." unless that TV has shown subtitles before. Never decide from its name.
4. **Tests.** JVM tests for the state mapping and the unsubscribe on close. Then a real Chromecast and a real DLNA TV.

## Limits of the subtitle conversion

Kept: text, bold, italic, underline, times, overlaps. Lost: positions, colours, fonts, karaoke, animation, drawings, speaker
names and cue settings. Cues with unreadable, empty or reversed times are dropped and counted. Limits: 4 MB per file,
20,000 cues, 2,000 characters per cue, 8 MB of output, 8 tracks. Old SRT files that are not UTF-8 or UTF-16 are read as
Latin-1, so other old encodings (Cyrillic, Greek, Arabic, Indian) show wrong letters.
